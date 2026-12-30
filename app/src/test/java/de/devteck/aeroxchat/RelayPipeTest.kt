package de.devteck.aeroxchat

import de.devteck.aeroxchat.call.*
import de.devteck.aeroxchat.network.AnonymousClient
import de.devteck.aeroxchat.util.AppSettings
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Der Weg über den eigenen Server, gegen einen kleinen WebSocket-Server im Test. */
class RelayPipeTest {
    private class Line(val s: Socket) {
        val input = DataInputStream(s.getInputStream())

        fun read(): ByteArray? = try {
            var out: ByteArray? = null
            while (out == null) {
                val op = input.readUnsignedByte() and 15
                val n = (input.readUnsignedByte() and 127).let { if (it == 126) input.readUnsignedShort() else it }
                val mask = ByteArray(4).also { input.readFully(it) }
                val data = ByteArray(n).also { input.readFully(it) }
                for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
                if (op == 8) return null
                if (op == 2) out = data
            }
            out
        } catch (_: IOException) { null }

        fun send(data: ByteArray, op: Int = 2) = synchronized(this) {
            val head = if (data.size < 126) byteArrayOf((128 or op).toByte(), data.size.toByte())
            else byteArrayOf((128 or op).toByte(), 126, (data.size shr 8).toByte(), data.size.toByte())
            s.getOutputStream().run { write(head + data); flush() }
        }
    }

    private val lines = LinkedBlockingQueue<Line>()
    @Volatile private var refuse = false
    private val server = ServerSocket(0, 20, InetAddress.getLoopbackAddress()).also { srv ->
        thread(isDaemon = true) {
            try {
                while (true) {
                    val s = srv.accept()
                    val r = s.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(r.read().toChar())
                    if (refuse) { s.getOutputStream().write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".toByteArray()); s.close(); continue }
                    assertFalse("keine Anmeldung, keine Aerox-ID", head.contains("X-Aerox", ignoreCase = true) || head.contains("AER-"))
                    val key = Regex("(?i)Sec-WebSocket-Key: (\\S+)").find(head)!!.groupValues[1]
                    val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
                    s.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
                    lines.add(Line(s))
                }
            } catch (_: IOException) {}
        }
    }

    @After fun stop() = server.close()

    private val token = ByteArray(RelayPipe.TOKEN) { it.toByte() }
    private fun open(host: Boolean = true) = RelayPipe.open(token, host, OkHttpClient(), "http://127.0.0.1:${server.localPort}/api/v1/call")
    private fun line() = lines.poll(5, TimeUnit.SECONDS)!!
    private fun frame(n: Int) = ByteArray(CallCrypto.FRAME) { n.toByte() }
    private fun until(ok: () -> Boolean) { val e = System.currentTimeMillis() + 5000; while (!ok()) { assertTrue("Zeit abgelaufen", System.currentTimeMillis() < e); Thread.sleep(5) } }

    @Test fun namesTheRoomFirst_thenOnlyWholeFrames() {
        for (host in listOf(true, false)) {
            val pipe = open(host)
            val l = line()
            assertArrayEquals(byteArrayOf(if (host) 0 else 1) + token, l.read())
            val w = pipe.wire()
            w.output.write(frame(5))
            assertArrayEquals(frame(5), l.read())
            l.send(frame(6)); l.send(frame(7))
            val got = ByteArray(2 * CallCrypto.FRAME).also { DataInputStream(w.input).readFully(it) }
            assertArrayEquals(frame(6) + frame(7), got)
            pipe.close()
        }
    }

    /** Alle direkten Verbindungen teilen sich einen Unterbau. Ein beendeter Anruf darf ihn nicht mit beenden, sonst geht keine Nachricht mehr hinaus. */
    @Test fun sharedClient_worksAgainAfterwards() {
        repeat(3) {
            val pipe = RelayPipe.open(token, true, AnonymousClient.fresh(), "http://127.0.0.1:${server.localPort}/api/v1/call")
            assertEquals(1 + RelayPipe.TOKEN, line().read()!!.size)
            pipe.close()
            assertFalse(AnonymousClient.fresh().dispatcher.executorService.isShutdown)
        }
    }

    @Test fun refused_orNobodyThere_isAnError() {
        refuse = true
        assertThrows(IOException::class.java) { open() }
        server.close()
        assertThrows(IOException::class.java) { open() }
    }

    @Test fun strangeData_closesTheWay() {
        listOf(ByteArray(299) to 2, ByteArray(301) to 2, "hallo".toByteArray() to 1).forEach { (data, op) ->
            val pipe = open()
            line().send(data, op)
            assertEquals(-1, pipe.wire().input.read())
            assertTrue(pipe.isClosed)
            assertThrows(IOException::class.java) { pipe.wire().output.write(frame(1)) }
        }
    }

    @Test fun reading_endsOnTimeout_andWhenClosed() {
        val pipe = open()
        pipe.readTimeoutMs = 300
        assertThrows(SocketTimeoutException::class.java) { pipe.wire().input.read() }
        pipe.readTimeoutMs = 0
        thread { Thread.sleep(200); pipe.close() }
        assertEquals(-1, pipe.wire().input.read())
        val other = open()
        line(); line().s.close()
        assertEquals(-1, other.wire().input.read())
    }

    /** Stockt die Leitung, darf sich hier kein alter Ton ansammeln. */
    @Test fun stalledLine_writingWaits_andEndsWhenClosed() {
        val pipe = open()
        val l = line() // liest nichts
        val w = pipe.wire()
        var n = 0
        var failed = false
        val t = thread { try { while (n < 200_000) { w.output.write(frame(1)); n++ } } catch (_: IOException) { failed = true } }
        var before = -1
        until { val still = n == before; before = n; if (!still) Thread.sleep(300); still && n > 0 }
        assertTrue(t.isAlive)
        pipe.close()
        t.join(3000)
        assertTrue(failed && !t.isAlive)
        l.s.close()
    }

    @Test fun setting_neverTogetherWithReceivingOverTor() {
        val v = AppSettings.Values()
        assertFalse(v.callsViaServer)
        assertFalse("nach dem Update bleibt es bei Tor", AppSettings.fromJson("{\"sendViaTor\":false}").callsViaServer)
        val on = v.withCallsViaServer(true)
        assertTrue(on.callsViaServer && on.sendViaTor)
        assertEquals(on, AppSettings.fromJson(AppSettings.toJson(on)))
        assertFalse(on.withReceiveViaTor(true).callsViaServer)
        assertFalse(v.withReceiveViaTor(true).withCallsViaServer(true).callsViaServer)
        assertFalse(AppSettings.fromJson("{\"receiveViaTor\":true,\"callsViaServer\":true}").callsViaServer)
        val off = v.withReceiveViaTor(true).withSendViaTor(false)
        assertTrue(off.callsViaServer && !off.receiveViaTor)
        assertFalse(off.withSendViaTor(true).callsViaServer)
        assertFalse(off.withCallsViaServer(false).callsViaServer)
    }
}
