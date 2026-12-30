package de.devteck.aeroxchat.call

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Ein Weg über den eigenen Server, der dort nur durchgereicht wird. Beide Handys nennen dieselbe zufällige Raumnummer aus dem
 * verschlüsselten Klingeln. Ausgewiesen und verschlüsselt wird darin genauso wie auf einem Weg durch Tor (siehe [CallCrypto]).
 * Der Server sieht aber beide IP-Adressen und die Gesprächszeit. Ohne Android-Klassen, per Unit-Test geprüft.
 */
internal class RelayPipe private constructor() : WebSocketListener() {
    private val incoming = ArrayBlockingQueue<ByteArray>(QUEUE)
    private val opened = CountDownLatch(1)
    private lateinit var socket: WebSocket
    @Volatile private var up = false
    @Volatile private var closed = false

    /** So lange wartet das Lesen auf das nächste Paket. */
    @Volatile var readTimeoutMs = 0L

    override fun onOpen(webSocket: WebSocket, response: Response) {
        up = true
        opened.countDown()
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        // Liest hier niemand mehr, soll auch der Server nicht beliebig viel nachschieben können.
        if (bytes.size != CallCrypto.FRAME || !incoming.offer(bytes.toByteArray(), 2, TimeUnit.SECONDS)) close()
    }

    override fun onMessage(webSocket: WebSocket, text: String) = close()
    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = close()
    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = close()
    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = close()

    val isClosed: Boolean get() = closed

    fun close() {
        closed = true
        opened.countDown()
        incoming.offer(END)
        if (::socket.isInitialized) socket.cancel()
    }

    fun wire() = Wire(input, output, ::close)

    private val input = object : InputStream() {
        private var now = END
        private var at = 0

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

        override fun read(into: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (at == now.size) {
                val end = if (readTimeoutMs > 0L) System.nanoTime() + readTimeoutMs * 1_000_000 else Long.MAX_VALUE
                while (true) {
                    val next = incoming.poll(250, TimeUnit.MILLISECONDS)
                    if (next != null && next !== END) { now = next; at = 0; break }
                    if (closed) return -1
                    if (System.nanoTime() >= end) throw SocketTimeoutException()
                }
            }
            val n = minOf(len, now.size - at)
            now.copyInto(into, off, at, at + n)
            at += n
            return n
        }
    }

    private val output = object : OutputStream() {
        override fun write(b: Int) = throw IOException("nur ganze Pakete")

        /** Wartet, solange die Leitung stockt. Sonst sammelte sich hier alter Ton an, den [CallLink] längst verwerfen würde. */
        override fun write(b: ByteArray, off: Int, len: Int) {
            while (!closed && socket.queueSize() > MAX_AHEAD) Thread.sleep(5)
            if (closed || !socket.send(b.toByteString(off, len))) throw IOException("getrennt")
        }
    }

    /** Verschickt kleine Pakete sofort und staut wenig: Ein voller Puffer hieße Sekunden an Verzögerung. */
    private object QuickSockets : SocketFactory() {
        private fun tune(s: Socket) = s.apply { tcpNoDelay = true; sendBufferSize = 8 * 1024 }
        override fun createSocket(): Socket = tune(Socket())
        override fun createSocket(host: String, port: Int): Socket = tune(Socket(host, port))
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = tune(Socket(host, port, local, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket = tune(Socket(host, port))
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = tune(Socket(host, port, local, localPort))
    }

    companion object {
        const val TOKEN = 32
        private const val URL = "https://trivor.devteck.de/api/v1/call"
        private const val OPEN_MS = 10_000L
        private const val PING_S = 6L
        private const val QUEUE = 64
        private const val MAX_AHEAD = 2L * CallCrypto.FRAME
        private val END = ByteArray(0)

        /**
         * Verbindet sich mit dem Raum [token]. [host]: als Anrufer, der auf den anderen wartet. [client] ist für jede Verbindung
         * neu und nicht angemeldet, der Server bekommt keine Aerox-ID genannt.
         */
        fun open(token: ByteArray, host: Boolean, client: OkHttpClient, url: String = URL): RelayPipe {
            require(token.size == TOKEN)
            val pipe = RelayPipe()
            val quick = client.newBuilder().socketFactory(QuickSockets).retryOnConnectionFailure(false).followRedirects(false)
                .connectTimeout(OPEN_MS, TimeUnit.MILLISECONDS).pingInterval(PING_S, TimeUnit.SECONDS).build()
            val request = Request.Builder().url(url).header("User-Agent", "AeroxChat-Android/1.2").build()
            pipe.socket = quick.newWebSocket(request, pipe)
            // Den Dispatcher nicht beenden: Ihn teilen sich alle Verbindungen aus AnonymousClient, auch die für Nachrichten.
            pipe.opened.await(OPEN_MS, TimeUnit.MILLISECONDS)
            if (!pipe.up || pipe.closed || !pipe.socket.send((byteArrayOf(if (host) 0 else 1) + token).toByteString())) {
                pipe.close()
                throw IOException("Server nicht erreichbar")
            }
            return pipe
        }
    }
}
