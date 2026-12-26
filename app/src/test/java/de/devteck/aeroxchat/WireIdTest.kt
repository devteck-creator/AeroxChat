package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.AeroxId
import de.devteck.aeroxchat.crypto.DeliveryPass
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.network.SecureNetworkClient
import de.devteck.aeroxchat.network.SendError
import de.devteck.aeroxchat.network.SendFailedException
import de.devteck.aeroxchat.network.WireId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class WireIdTest {
    private val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().public
    private val b64 = Base64.getEncoder().encodeToString(key.encoded)
    private val short = AeroxId.fromPublicKey(key)
    private val full = AeroxId.full(b64)
    private fun contact(keyB64: String = "", fullId: String = "") = Contact(id = "k", name = "K", trivorId = short, publicKeyBase64 = keyB64, fullId = fullId)

    @Test
    fun ownAddressIsLong() {
        assertTrue(AeroxId.isFull(full))
        assertEquals(full, WireId.own(short, key))
        assertEquals(full, WireId.own(" ${short.lowercase()} ", key))
        // Ohne oder mit fremdem Schlüssel nichts erfinden.
        assertEquals(short, WireId.own(short, null))
        assertEquals("AER-0000-0000-0000", WireId.own("AER-0000-0000-0000", key))
    }

    @Test
    fun contactAddressIsAsLongAsKnown() {
        assertEquals(full, WireId.of(contact(b64), short))
        assertEquals(full, WireId.of(contact(fullId = full), short)) // lang eingetippt, Schlüssel fehlt noch
        assertEquals(short, WireId.of(contact(), short)) // kurz eingetippt
        assertEquals(short, WireId.of(null, short))
    }

    @Test
    fun anotherKeyWithTheSameShortIdIsNotTheContact() {
        val other = AeroxId.full(Base64.getEncoder().encodeToString("ein anderer Schlüssel".toByteArray()))
        for (c in listOf(contact(b64), contact(fullId = full))) {
            assertTrue(WireId.isFrom(c, full))
            assertTrue(WireId.isFrom(c, "")) // vom Server nicht genannt
            assertFalse(WireId.isFrom(c, other))
            assertFalse(WireId.isUnknown(c))
        }
        assertTrue(WireId.isUnknown(contact()))
        assertTrue(WireId.isFrom(contact(), other))
        assertTrue(WireId.isFrom(null, other))
    }

    @Test
    fun onlyLongIdsAreAddresses() {
        assertEquals(full, WireId.fullOrBlank(full))
        listOf("", short, full.lowercase(), full.dropLast(5)).forEach { assertEquals(it, "", WireId.fullOrBlank(it)) }
    }

    /** An eine kurze ID geht nichts hinaus, auch kein Versuch. Die ungültige Serveradresse würde sonst einen anderen Fehler ergeben. */
    @Test
    fun nothingIsSentToAShortId() = kotlinx.coroutines.runBlocking {
        val env = EncryptedMessageEnvelope("m", short, short, "AAAA", "", "")
        val error = SecureNetworkClient("https://localhost:1").sendMessage(env, short).exceptionOrNull()
        assertEquals("lange Aerox-ID fehlt", (error as SendFailedException).message)
        assertEquals(SendError.OTHER, error.error)
    }

    @Test
    fun passNamesTheExactKey() {
        assertEquals(full, WireId.fromPass(DeliveryPass.header(b64, 5L, "sig"), short))
        assertEquals(full, WireId.fromPass("2.$b64.5.sig", short))
        listOf("", "kaputt", "1.", "1.kein Schlüssel!.5.sig").forEach { assertEquals(it, short, WireId.fromPass(it, short)) }
    }

    @Test
    fun insideTheAppIdsStayShort() {
        assertEquals(short, WireId.incoming(full))
        assertEquals(short, WireId.incoming(short))
        assertEquals("", WireId.incoming(""))
        val typo = full.dropLast(1) + if (full.last() == '0') '1' else '0'
        assertEquals(typo, WireId.incoming(typo))
    }
}
