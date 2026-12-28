package de.devteck.aeroxchat.tor

import android.net.LocalSocket
import android.os.SystemClock
import de.devteck.aeroxchat.network.Pins
import de.devteck.aeroxchat.util.AppSettings
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.security.SecureRandom
import java.util.Collections
import java.util.WeakHashMap
import javax.net.SocketFactory

/**
 * Angemeldete Verbindungen über Tor: Empfang, Abholen, Registrieren. Der Server weiß dabei, wer sich anmeldet, sieht aber keine
 * IP-Adresse. Diese Verbindungen teilen sich einen Weg, denn sie gehören ohnehin erkennbar zusammen. Verborgene Nachrichten
 * nehmen nie diesen Weg, siehe [connectPath].
 */
object Receive {
    /** Wahl des Nutzers in den Einstellungen. */
    val viaTor: Boolean get() = AppSettings.values.receiveViaTor

    /** Seit wann die Verbindung zum Server entsteht, oder wie lange der Aufbau gedauert hat. */
    internal val watch = Stopwatch().apply { begin(SystemClock.elapsedRealtime()) }

    /** Die Verbindung zum Server steht, für die Anzeige. */
    var connected: Boolean
        get() = watch.isDone()
        internal set(on) {
            val now = SystemClock.elapsedRealtime()
            if (on) watch.done(now) else if (watch.isDone()) watch.begin(now)
        }

    /** Für diesen Namen unterschreibt die App, egal auf welchem Weg. */
    const val SIGN_HOST = Pins.HOST
    const val WS = "ws://${Onion.HOST}/ws/"

    /** So lange darf der Aufbau samt Anmeldung dauern. */
    const val OPEN_MS = 60_000L

    private val random = SecureRandom()
    private val users: MutableMap<LocalSocket, ByteArray> = Collections.synchronizedMap(WeakHashMap())

    @Volatile
    private var user = fresh()

    private fun fresh() = ByteArray(16).also { random.nextBytes(it) }

    /** Alles Bisherige vergessen, zum Beispiel nach dem Wechsel der Betriebsart. */
    fun reset() { user = fresh() }

    /** Der erste Versuch nimmt den Weg von vorhin, das geht ohne neuen Aufbau. Jeder weitere einen neuen. */
    internal fun userFor(first: Boolean): ByteArray = if (first) user else fresh()

    internal fun opening(s: LocalSocket, u: ByteArray) { users[s] = u }

    internal fun won(s: LocalSocket) { users[s]?.let { user = it } }

    fun client(base: OkHttpClient.Builder): OkHttpClient.Builder = base
        .proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            // Den Namen löst Tor auf. Hier darf keine Anfrage ins normale Netz gehen.
            override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
        })
        .followRedirects(false)
        // Eine von selbst wiederholte Anfrage trüge dieselbe Unterschrift, der Server lehnt sie ab. Eine neue Verbindung kostet auf
        // dem bestehenden Weg fast nichts.
        .retryOnConnectionFailure(false)
        .connectionPool(okhttp3.ConnectionPool(0, 1, java.util.concurrent.TimeUnit.SECONDS))
        .socketFactory(ReceiveSocketFactory)
}

internal object ReceiveSocketFactory : SocketFactory() {
    override fun createSocket(): Socket = TorSocket(40_000, receive = true)
    override fun createSocket(host: String?, port: Int): Socket = throw IOException("nicht vorgesehen")
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = throw IOException("nicht vorgesehen")
    override fun createSocket(host: InetAddress?, port: Int): Socket = throw IOException("nicht vorgesehen")
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = throw IOException("nicht vorgesehen")
}
