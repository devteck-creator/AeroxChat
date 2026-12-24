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

/** Verbindung über Tor zum Onion-Dienst des Servers. Ein anderes Ziel ist nicht vorgesehen. */
internal class TorSocket(private val connectMs: Int) : Socket() {
    private var socket: LocalSocket? = null

    @Volatile
    private var closed = false
    private var timeout = 0

    override fun connect(endpoint: SocketAddress?) = connect(endpoint, 0)

    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        try {
            val s = Tor.open()
            synchronized(this) { socket = s }
            if (closed) {
                close()
                throw SocketException("geschlossen")
            }
            s.soTimeout = connectMs
            Socks5.connect(s.inputStream, s.outputStream, Onion.HOST, Onion.PORT, ByteArray(16).also { SecureRandom().nextBytes(it) })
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
        closed = true
        val s = synchronized(this) { socket } ?: return
        // Weckt auch einen Lesevorgang, der gerade wartet. close allein tut das bei diesen Verbindungen nicht.
        try { s.shutdownInput() } catch (_: IOException) {}
        try { s.shutdownOutput() } catch (_: IOException) {}
        try { s.close() } catch (_: IOException) {}
    }

}

/** Der zweite Versuch wartet länger: Der allererste Start lädt das Verzeichnis des Tor-Netzes, das kann über eine halbe Minute dauern. */
internal class TorSocketFactory(second: Boolean) : SocketFactory() {
    private val connectMs = if (second) 40_000 else 20_000

    override fun createSocket(): Socket = TorSocket(connectMs)
    override fun createSocket(host: String?, port: Int): Socket = throw IOException("nicht vorgesehen")
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = throw IOException("nicht vorgesehen")
    override fun createSocket(host: InetAddress?, port: Int): Socket = throw IOException("nicht vorgesehen")
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = throw IOException("nicht vorgesehen")
}
