package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.AeroxId
import de.devteck.aeroxchat.crypto.DeliveryPass
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.network.WireId
import org.junit.Assert.assertEquals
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
