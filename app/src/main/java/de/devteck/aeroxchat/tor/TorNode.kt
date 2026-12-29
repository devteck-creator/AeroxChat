package de.devteck.aeroxchat.tor

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import net.freehaven.tor.control.TorControlCommands
import net.freehaven.tor.control.TorControlConnection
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
        File(applicationContext.cacheDir, DIR).deleteRecursively() // Dort lag es bis Version 2.10.0.
        super.onCreate()
        thread(name = "tor-socket") { openSocket() }
    }

    /**
     * Hier legt Tor das geladene Verzeichnis ab. Den üblichen Zwischenspeicher räumt Android bei knappem Speicher weg. Geschieht
     * das während des Starts, bleibt Tor stehen, und sonst müsste es beim nächsten Start alles neu laden.
     */
    override fun getCacheDir(): File = File(dir(this), "cache").apply { mkdirs() }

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
            val control = connectControl()
            if (control != null) {
                commands = control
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

    /** Hierüber bekommt Tor seine Befehle. */
    @Volatile
    private var commands: TorControlConnection? = null
    private var own: TorControlConnection? = null

    /**
     * Die Bibliothek verbindet sich, sobald die Steuerdatei angelegt ist. Manchmal ist sie dabei schneller als Tor, das dort
     * erst einen Augenblick später lauscht. Dann gibt sie endgültig auf, und die Verbindung entsteht hier. null: noch nicht soweit.
     */
    private fun connectControl(): TorControlConnection? {
        if (libraryTries()) return null
        libraryControl()?.let { return it }
        val socket = LocalSocket()
        return try {
            socket.connect(LocalSocketAddress(File(dir(this), "data/$CONTROL").absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
            // Lauscht Tor, dann hat die Bibliothek ihren Versuch sicher begonnen. Erst jetzt sagt die Prüfung, ob er vorbei ist:
            // Eine Einstellung, die sich währenddessen ändert, brächte sie zum Absturz.
            if (libraryTries()) return null.also { socket.close() }
            libraryControl()?.let { ready -> return ready.also { socket.close() } }
            TorControlConnection(socket.inputStream, socket.outputStream).apply {
                launchThread(true)
                authenticate(ByteArray(0))
                own = this
            }
        } catch (_: java.io.IOException) {
            try { socket.close() } catch (_: java.io.IOException) {}
            null
        }
    }

    private fun libraryTries(): Boolean {
        val threads = arrayOfNulls<Thread>(Thread.activeCount() + 16)
        return threads.take(Thread.enumerate(threads)).any { it?.name == CONTROL }
    }

    private fun libraryControl(): TorControlConnection? = torControlConnection?.takeIf { getSocksPort() == 0 && getHttpTunnelPort() == 0 }

    /** Schreibt für die Anzeige der App auf, wie weit Tor beim Starten ist. Danach gibt es nichts mehr zu tun. */
    private fun watchStart() {
        val begin = SystemClock.elapsedRealtime()
        var last = 0
        while (last < 100) {
            val now = try {
                Regex("PROGRESS=(\\d+)").find(commands?.getInfo("status/bootstrap-phase").orEmpty())?.groupValues?.get(1)?.toInt()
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

    private val main = Handler(Looper.getMainLooper())
    private val controlThread = Executors.newSingleThreadExecutor()
    private var network: ConnectivityManager.NetworkCallback? = null

    /**
     * Tor merkt selbst nicht, dass das Netz weg ist. Es versucht zweimal je Sekunde weiter, sich zu verbinden, und hält jeden
     * Einstiegsknoten, der dabei nicht antwortet, für defekt, auch seine festen. Danach muss es erst fremde durchprobieren.
     * Ohne Netz bleibt es deshalb ausgeschaltet. Das Ausschalten verwirft auch tote Verbindungen.
     *
     * Ein neues Netz meldet Android, bevor es funktioniert. Eine Sekunde darin genügt, um alle festen Einstiegsknoten
     * abzuschreiben. Tor geht deshalb erst an, wenn Android es geprüft hat, oder nach [CHECK_MS]: Manche Netze bestehen die Prüfung nie.
     */
    private fun watchNetwork() {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val online = cm.activeNetwork != null
        val callback = object : ConnectivityManager.NetworkCallback() {
            private val state = NetworkState(online)
            private var unchecked: Network? = null

            override fun onAvailable(network: Network) {
                if (!state.available(network)) return
                stopNetwork()
                unchecked = network
                main.postDelayed({ use(network) }, CHECK_MS)
            }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) use(network)
            }
            private fun use(network: Network) {
                if (unchecked != network) return
                unchecked = null
                restartNetwork()
            }
            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                if (state.blocked(blocked)) restartNetwork() else if (blocked) stopNetwork()
            }
            override fun onLost(network: Network) {
                state.lost()
                unchecked = null
                stopNetwork()
            }
        }
        try {
            if (!online) stopNetwork()
            cm.registerDefaultNetworkCallback(callback, main)
            network = callback
        } catch (_: Exception) {}
    }

    private fun stopNetwork() = control { it.setConf("DisableNetwork", "1") }

    private fun restartNetwork(forget: Boolean = false) = control {
        it.setConf("DisableNetwork", "1")
        if (forget) it.signal("NEWNYM")
        it.setConf("DisableNetwork", "0")
        if (callAddress != null) {
            main.removeCallbacks(calmRenew)
            if (++callRestarts >= CALL_RESTARTS) publishCall(it) else main.postDelayed(calmRenew, CALL_CALM_MS)
        }
    }

    private fun control(block: (net.freehaven.tor.control.TorControlConnection) -> Unit) = try {
        controlThread.execute {
            try {
                commands?.let(block)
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
        if (intent?.action == ACTION_CALL_OPEN) intent.getStringExtra(EXTRA_CALL)?.let { id -> control { openCall(it, id) } }
        if (intent?.action == ACTION_CALL_RENEW) control { if (callAddress != null && SystemClock.elapsedRealtime() - callPublished > CALL_RENEW_MS) publishCall(it) }
        if (intent?.action == ACTION_CALL_CLOSE) control { closeCall(it) }
        stopSelf(startId) // Am Leben hält den Dienst nur die Bindung aus [Tor].
        return START_NOT_STICKY
    }

    /** Adresse des laufenden Anrufs. Nur auf [controlThread] benutzen. */
    private var callAddress: String? = null
    private var callKey: String? = null
    private var callRestarts = 0
    private var callPublished = 0L

    /** In Ruhe statt mitten in der nächsten Störung. Laufende Verbindungen bleiben dabei bestehen. */
    private val calmRenew = Runnable { control { if (callAddress != null && callRestarts > 0) publishCall(it) } }

    /**
     * Meldet die Adresse an, unter demselben Schlüssel auch erneut. Tor baut nur 28 Verbindungen in fünf Minuten zu den Stellen
     * auf, über die sie zu erreichen ist, und braucht nach jedem Netzwechsel neue. Frisch angemeldet zählt es von vorn.
     */
    private fun publishCall(c: TorControlConnection): String {
        callAddress?.let { try { c.delOnion(it) } catch (_: java.io.IOException) {} }
        callRestarts = 0
        callPublished = SystemClock.elapsedRealtime()
        val made = c.addOnion(callKey ?: "NEW:ED25519-V3", mapOf(CALL_PORT to "unix:" + callSocketFile(this).absolutePath))
        // Der Schlüssel steht nur im Arbeitsspeicher und ist mit dem Anruf wieder weg.
        made[TorControlCommands.HS_PRIVKEY]?.let { callKey = it }
        return made.getValue(TorControlCommands.HS_ADDRESS)
    }

    /**
     * Für die Dauer eines Anrufs ist dieses Handy über eine neue, zufällige Tor-Adresse erreichbar. Tor reicht Verbindungen an
     * eine Datei im privaten Ordner der App weiter, andere Apps kommen nicht heran. Die Adresse steht danach in [callFile],
     * dazu, wie oft sie schon im Tor-Netz hinterlegt ist.
     */
    private fun openCall(c: net.freehaven.tor.control.TorControlConnection, id: String) {
        closeCall(c)
        try {
            var uploads = 0
            val listener = net.freehaven.tor.control.RawEventListener { event, data ->
                val address = callAddress
                if (event == "HS_DESC" && address != null && data.startsWith("UPLOADED $address")) writeCall(id, address, ++uploads)
            }
            callListener = listener
            c.addRawEventListener(listener)
            c.setEvents(listOf("HS_DESC"))
            val address = publishCall(c)
            callAddress = address
            writeCall(id, address, uploads)
        } catch (e: Exception) {
            android.util.Log.e("TorNode", "Anruf: ${e.javaClass.simpleName}")
            writeCall(id, "-", 0)
        }
    }

    private var callListener: net.freehaven.tor.control.RawEventListener? = null

    private fun closeCall(c: net.freehaven.tor.control.TorControlConnection) {
        callListener?.let { c.removeRawEventListener(it) }
        callListener = null
        val address = callAddress ?: return
        callAddress = null
        callKey = null
        callFile(this).delete()
        try { c.delOnion(address) } catch (_: java.io.IOException) {}
    }

    @Synchronized
    private fun writeCall(id: String, address: String, uploads: Int) {
        try {
            val tmp = File(dir(this), "anruf.tmp")
            tmp.writeText("$id $address $uploads")
            tmp.renameTo(callFile(this))
        } catch (_: java.io.IOException) {}
    }

    override fun onDestroy() {
        network?.let { try { (getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it) } catch (_: Exception) {} }
        controlThread.shutdown()
        try { own?.shutdownTor("SHUTDOWN") } catch (_: java.io.IOException) {} // Sonst beendet die Bibliothek Tor selbst.
        super.onDestroy()
        // Die Bibliothek merkt sich Zustände im Prozess: jedes Mal frisch beginnen.
        main.postDelayed({ Process.killProcess(Process.myPid()) }, 1_000)
    }

    companion object {
        const val ACTION_REFRESH = "refresh"
        const val ACTION_FORGET = "forget"
        const val ACTION_MODE = "mode"
        const val ACTION_CALL_OPEN = "call_open"
        const val ACTION_CALL_CLOSE = "call_close"
        const val ACTION_CALL_RENEW = "call_renew"
        const val EXTRA_CALL = "call"
        const val CALL_PORT = 7000
        private const val CHECK_MS = 3_000L
        private const val CALL_RESTARTS = 3
        private const val CALL_CALM_MS = 25_000L
        private const val CALL_RENEW_MS = 30_000L
        private const val START_MS = 30_000L
        private const val DIR = "TorService" // von der Bibliothek vorgegeben
        private const val CONTROL = "ControlSocket" // ebenso, Datei und Faden heißen gleich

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

        /** Hier nimmt die App während eines Anrufs Verbindungen von Tor an. */
        fun callSocketFile(context: Context): File = File(dir(context), "data/anruf")

        private fun callFile(context: Context) = File(dir(context), "anruf")

        /** Stand des Anrufs [id]: Adresse ("-": hat nicht geklappt) und wie oft sie hinterlegt ist. null: noch nichts. */
        fun call(context: Context, id: String): Pair<String, Int>? = try {
            callFile(context).readText().split(" ").takeIf { it.size == 3 && it[0] == id }?.let { it[1] to it[2].toInt() }
        } catch (_: Exception) {
            null
        }
    }
}
