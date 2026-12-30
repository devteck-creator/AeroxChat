package de.devteck.aeroxchat.tor

import android.net.LocalSocket
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.security.SecureRandom
import javax.net.SocketFactory

/** SOCKS5-Anmeldung und Verbindungswunsch (RFC 1928, 1929). Ohne Android-Klassen, per Unit-Test geprüft. */
internal object Socks5 {
    /** [user] ist jedes Mal ein anderer Zufallswert: Tor baut dafür einen eigenen Weg auf. */
    fun connect(input: InputStream, output: OutputStream, host: String, port: Int, user: ByteArray) {
        require(user.size in 1..255 && host.length in 1..255)
        val i = DataInputStream(input)
        output.write(byteArrayOf(5, 1, 2))
        output.flush()
        if (i.readUnsignedByte() != 5 || i.readUnsignedByte() != 2) throw TorUnavailableException("Anmeldung nicht möglich")
        output.write(byteArrayOf(1, user.size.toByte()) + user + byteArrayOf(1, 0x30))
        output.flush()
        i.readUnsignedByte()
        if (i.readUnsignedByte() != 0) throw TorUnavailableException("Anmeldung abgelehnt")
        val name = host.toByteArray(Charsets.US_ASCII)
        output.write(byteArrayOf(5, 1, 0, 3, name.size.toByte()) + name + byteArrayOf((port shr 8).toByte(), port.toByte()))
        output.flush()
        i.readUnsignedByte()
        val reply = i.readUnsignedByte()
        if (reply != 0) throw TorUnavailableException("keine Verbindung ($reply)", retry = true)
        i.readUnsignedByte()
        val rest = when (i.readUnsignedByte()) {
            1 -> 4
            4 -> 16
            else -> i.readUnsignedByte()
        } + 2
        i.readFully(ByteArray(rest))
    }
}

/**
 * Einzelne Wege durch Tor bleiben hängen. Antwortet einer nicht zügig, beginnt daneben ein zweiter und dritter, der schnellste zählt.
 * Ohne Android-Klassen, per Unit-Test geprüft.
 */
internal object TorRace {
    val STARTS_MS = listOf(0L, 6_000L, 13_000L)

    /**
     * [discard] bekommt jede Verbindung, die zu spät fertig wurde. Übertragen wird nur über die eine, die zurückkommt.
     * [slow] läuft, bevor ein weiterer Weg beginnt, weil die bisherigen zu lange brauchen.
     */
    fun <T : Any> first(starts: List<Long>, totalMs: Long, discard: (T) -> Unit, slow: () -> Unit = {}, open: () -> T): T {
        val results = java.util.concurrent.LinkedBlockingQueue<Result<T>>()
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val begin = System.nanoTime()
        fun elapsed() = (System.nanoTime() - begin) / 1_000_000
        var started = 0
        var running = 0
        var last: Throwable? = null
        try {
            while (true) {
                if (started < starts.size && (running == 0 || elapsed() >= starts[started])) {
                    if (running > 0) slow()
                    started++
                    running++
                    kotlin.concurrent.thread(name = "tor-weg", isDaemon = true) {
                        val r = runCatching(open)
                        synchronized(done) { if (done.get()) r.onSuccess(discard) else results.add(r) }
                    }
                }
                if (running == 0) throw last!!
                val until = if (started < starts.size) minOf(starts[started], totalMs) else totalMs
                val r = results.poll((until - elapsed()).coerceAtLeast(1L), java.util.concurrent.TimeUnit.MILLISECONDS)
                if (r != null) {
                    running--
                    r.onSuccess { return it }
                    last = r.exceptionOrNull()
                    // Tor selbst läuft nicht: Weitere Wege helfen nicht.
                    if (last is TorUnavailableException && !last.retry) throw last
                } else if (elapsed() >= totalMs) throw java.net.SocketTimeoutException("kein Weg")
            }
        } finally {
            synchronized(done) {
                done.set(true)
                results.forEach { it.onSuccess(discard) }
            }
        }
    }
}

/** Neuer eigener Weg durch Tor zum Server. [opened] bekommt die Verbindung vor dem Aufbau, damit sie sich abbrechen lässt. */
internal fun connectPath(connectMs: Int, user: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }, opened: (LocalSocket) -> Unit = {}): LocalSocket =
    connectOnion(Onion.HOST, Onion.PORT, connectMs, user, opened)

/** Eigener Weg durch Tor zu einem Onion-Dienst. */
internal fun connectOnion(host: String, port: Int, connectMs: Int, user: ByteArray, opened: (LocalSocket) -> Unit): LocalSocket {
    val s = Tor.open()
    try {
        opened(s)
        s.soTimeout = connectMs
        Socks5.connect(s.inputStream, s.outputStream, host, port, user)
        return s
    } catch (e: TorUnavailableException) {
        shut(s)
        throw e
    } catch (e: IOException) {
        shut(s)
        throw TorUnavailableException("Tor antwortet nicht: ${e.javaClass.simpleName}", retry = true)
    }
}

internal fun shut(s: LocalSocket) {
    // Weckt auch einen Lesevorgang, der gerade wartet. close allein tut das bei diesen Verbindungen nicht.
    try { s.shutdownInput() } catch (_: IOException) {}
    try { s.shutdownOutput() } catch (_: IOException) {}
    try { s.close() } catch (_: IOException) {}
}

/** Verbindung über Tor zum Onion-Dienst des Servers. Ein anderes Ziel ist nicht vorgesehen. */
internal class TorSocket(private val connectMs: Int, private val receive: Boolean = false) : Socket() {
    private val paths = java.util.concurrent.atomic.AtomicInteger()
    private var socket: LocalSocket? = null
    private val opening = ArrayList<LocalSocket>()

    @Volatile
    private var closed = false
    private var timeout = 0

    override fun connect(endpoint: SocketAddress?) = connect(endpoint, 0)

    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        try {
            // Der Vorrat ist für verborgene Nachrichten da.
            val s = (if (receive) null else TorPaths.take())
                ?: TorRace.first(TorRace.STARTS_MS.map { it * Tor.patience() }, connectMs.toLong(), ::shut, if (receive) ({}) else Tor::slow) { path() }.also { Tor.worked() }
            val late = synchronized(this) {
                socket = s
                opening.filter { it !== s }.also { opening.clear() }
            }
            late.forEach(::shut)
            if (receive) Receive.won(s)
            if (closed) {
                close()
                throw SocketException("geschlossen")
            }
            s.soTimeout = this.timeout
        } catch (e: TorUnavailableException) {
            close()
            throw e
        } catch (e: IOException) {
            close()
            // Einzelne Wege bleiben hängen: Ein neuer klappt meist sofort.
            throw TorUnavailableException("Tor antwortet nicht: ${e.javaClass.simpleName}", retry = true)
        }
    }

    /** Ein eigener Weg zum Server. */
    private fun path(): LocalSocket {
        if (!receive) return connectPath(connectMs) { opened(it) }
        val user = Receive.userFor(first = paths.getAndIncrement() == 0)
        return connectPath(connectMs, user) { Receive.opening(it, user); opened(it) }
    }

    private fun opened(s: LocalSocket) {
        val wanted = synchronized(this) { (!closed && socket == null).also { if (it) opening.add(s) } }
        if (!wanted) throw SocketException("geschlossen")
    }

    private fun open(): LocalSocket = socket?.takeIf { !closed } ?: throw SocketException("nicht verbunden")

    override fun getInputStream(): InputStream = open().inputStream
    override fun getOutputStream(): OutputStream = open().outputStream
    override fun isConnected(): Boolean = socket != null
    override fun isClosed(): Boolean = closed
    override fun isInputShutdown(): Boolean = closed
    override fun isOutputShutdown(): Boolean = closed
    override fun getSoTimeout(): Int = timeout
    override fun setSoTimeout(timeout: Int) {
        this.timeout = timeout
        socket?.takeIf { !closed }?.soTimeout = timeout
    }
    override fun setTcpNoDelay(on: Boolean) {}

    override fun close() {
        synchronized(this) {
            closed = true
            (opening + listOfNotNull(socket)).also { opening.clear() }
        }.forEach(::shut)
    }
}

/** Der zweite Versuch wartet länger: Der allererste Start lädt das Verzeichnis des Tor-Netzes, das kann über eine halbe Minute dauern. */
internal class TorSocketFactory(second: Boolean) : SocketFactory() {
    private val connectMs = (if (second) 40_000 else 20_000) * Tor.patience()

    override fun createSocket(): Socket = TorSocket(connectMs)
    override fun createSocket(host: String?, port: Int): Socket = throw IOException("nicht vorgesehen")
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = throw IOException("nicht vorgesehen")
    override fun createSocket(host: InetAddress?, port: Int): Socket = throw IOException("nicht vorgesehen")
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = throw IOException("nicht vorgesehen")
}
