package de.devteck.aeroxchat

import de.devteck.aeroxchat.model.SendStatus
import de.devteck.aeroxchat.network.SendError
import de.devteck.aeroxchat.tor.Onion
import de.devteck.aeroxchat.tor.Socks5
import de.devteck.aeroxchat.tor.TorUnavailableException
import de.devteck.aeroxchat.util.AppSettings
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.security.MessageDigest

class TorTest {
    private val user = ByteArray(16) { (it + 1).toByte() }

    private fun run(vararg reply: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val input = ByteArrayInputStream(ByteArray(reply.size) { reply[it].toByte() })
        Socks5.connect(input, out, "abc.onion", 80, user)
        assertEquals("alles gelesen, nichts zu viel", 0, input.available())
        return out.toByteArray()
    }

    @Test
    fun sendetAnmeldungUndZiel() {
        val sent = run(5, 2, 1, 0, 5, 0, 0, 1, 0, 0, 0, 0, 0, 0)
        val expected = byteArrayOf(5, 1, 2, 1, 16) + user + byteArrayOf(1, 0x30, 5, 1, 0, 3, 9) + "abc.onion".toByteArray() + byteArrayOf(0, 80)
        assertArrayEquals(expected, sent)
    }

    @Test
    fun liestAlleAdressarten() {
        run(5, 2, 1, 0, 5, 0, 0, 4, *IntArray(18))
        run(5, 2, 1, 0, 5, 0, 0, 3, 2, 65, 66, 0, 0)
    }

    @Test
    fun meldetFehler() {
        val noRoute = assertThrows(TorUnavailableException::class.java) { run(5, 2, 1, 0, 5, 4, 0, 1) }
        assertTrue(noRoute.retry)
        // Ohne Anmeldung gäbe es keinen eigenen Weg je Nachricht: dann lieber gar nicht.
        assertThrows(TorUnavailableException::class.java) { run(5, 0) }
        assertThrows(TorUnavailableException::class.java) { run(5, 2, 1, 1) }
        assertThrows(EOFException::class.java) { run(5, 2, 1) }
    }

    /** Ein Tippfehler in der Adresse würde jede verborgene Nachricht aufhalten. */
    @Test
    fun onionAdresseIstGueltigUndUeberallGleich() {
        assertTrue(Onion.HOST, Regex("[a-z2-7]{56}\\.onion").matches(Onion.HOST))
        val bits = Onion.HOST.removeSuffix(".onion").map { "abcdefghijklmnopqrstuvwxyz234567".indexOf(it).toString(2).padStart(5, '0') }.joinToString("")
        val raw = bits.chunked(8).map { it.toInt(2).toByte() }.toByteArray()
        assertEquals(35, raw.size)
        assertEquals(3, raw[34].toInt())
        val sum = MessageDigest.getInstance("SHA3-256").digest(".onion checksum".toByteArray() + raw.copyOf(32) + 3.toByte())
        assertArrayEquals(sum.copyOf(2), raw.copyOfRange(32, 34))
        val xml = File("src/main/res/xml/network_security_config.xml").readText()
        assertEquals(listOf(Onion.HOST), Regex("<domain [^>]*>([^<]*)<").findAll(xml).map { it.groupValues[1] }.toList())
        assertTrue(xml.contains("<base-config cleartextTrafficPermitted=\"false\""))
    }

    @Test
    fun einstellungStandardAn() {
        assertTrue(AppSettings.fromJson("{}").sendViaTor)
        assertFalse(AppSettings.fromJson(AppSettings.toJson(AppSettings.Values(sendViaTor = false))).sendViaTor)
    }

    @Test
    fun statusOhneTor() {
        val s = SendStatus.pendingFor(SendError.NO_TOR)
        assertEquals(SendStatus.PENDING_NO_TOR, s)
        assertFalse(SendStatus.isFailed(s))
        assertTrue(SendStatus.label(s).contains("Tor"))
    }

    // ---- Netz weg und wieder da

    @Test
    fun onlyRealNetworkChangesCount() {
        val s = de.devteck.aeroxchat.tor.NetworkState(online = true)
        assertFalse(s.available("wlan"))      // war schon da
        assertFalse(s.available("wlan"))
        assertTrue(s.available("mobil"))      // Wechsel ohne Lücke
        s.lost()
        assertTrue(s.available("mobil"))      // Flugmodus
        assertFalse(s.blocked(false)); assertFalse(s.blocked(true)); assertTrue(s.blocked(false)); assertFalse(s.blocked(false))
        assertTrue(de.devteck.aeroxchat.tor.NetworkState(online = false).available("wlan")) // ohne Netz gestartet
    }

    // ---- Mehrere Wege nebeneinander

    private fun race(vararg paths: () -> String, starts: List<Long> = listOf(0L, 100L, 200L), total: Long = 1_500L, late: MutableList<String> = mutableListOf()): String {
        val n = java.util.concurrent.atomic.AtomicInteger(0)
        return de.devteck.aeroxchat.tor.TorRace.first(starts, total, { synchronized(late) { late.add(it) } }) { paths[n.getAndIncrement()]() }
    }

    /** Nur ein hängender Weg lässt die Zugänge zum Server neu laden, ein schneller nie. */
    @Test
    fun onlyASlowPathIsReported() {
        fun reports(firstMs: Long): Int {
            val slow = java.util.concurrent.atomic.AtomicInteger(0)
            val n = java.util.concurrent.atomic.AtomicInteger(0)
            de.devteck.aeroxchat.tor.TorRace.first(listOf(0L, 300L), 3_000L, {}, { slow.incrementAndGet() }) {
                if (n.getAndIncrement() == 0) Thread.sleep(firstMs)
                "weg"
            }
            return slow.get()
        }
        assertEquals(0, reports(0))
        assertEquals(1, reports(1_500))
    }

    @Test
    fun fastPathNeedsNoSecond() {
        val used = java.util.concurrent.atomic.AtomicInteger(0)
        assertEquals("a", race({ used.incrementAndGet(); "a" }, { used.incrementAndGet(); "b" }))
        Thread.sleep(250)
        assertEquals(1, used.get())
    }

    @Test
    fun hangingPathIsOvertakenAndClosed() {
        val late = java.util.Collections.synchronizedList(mutableListOf<String>())
        assertEquals("b", race({ Thread.sleep(500); "a" }, { "b" }, late = late))
        Thread.sleep(700)
        assertEquals(listOf("a"), late.toList())
    }

    @Test
    fun failedPathStartsTheNextAtOnce() {
        val t = System.nanoTime()
        assertEquals("b", race({ throw de.devteck.aeroxchat.tor.TorUnavailableException("x", retry = true) }, { "b" }, starts = listOf(0L, 5_000L), total = 6_000L))
        assertTrue((System.nanoTime() - t) / 1_000_000 < 3_000)
    }

    @Test
    fun givesUpWhenTorIsDownOrNothingAnswers() {
        val down = org.junit.Assert.assertThrows(de.devteck.aeroxchat.tor.TorUnavailableException::class.java) {
            race({ throw de.devteck.aeroxchat.tor.TorUnavailableException("aus") }, { "b" })
        }
        assertEquals("aus", down.message)
        org.junit.Assert.assertThrows(java.net.SocketTimeoutException::class.java) {
            race({ Thread.sleep(900); "a" }, { Thread.sleep(900); "b" }, { Thread.sleep(900); "c" }, total = 400L)
        }
    }
}
