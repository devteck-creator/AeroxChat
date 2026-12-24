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
}
