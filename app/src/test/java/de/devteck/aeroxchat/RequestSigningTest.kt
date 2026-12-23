package de.devteck.aeroxchat

import de.devteck.aeroxchat.network.RequestSigner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

class RequestSigningTest {

    private val keys = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private fun canonical(body: String = "{\"a\":1}", ts: Long = 1_700_000_000_000L, id: String = "AER-AAAA-BBBB-CCCC") =
        RequestSigner.canonicalString(
            method = "post",
            host = "Trivor.DevTeck.de",
            encodedPath = "/api/v1/messages",
            encodedQuery = "",
            timestampMs = ts,
            nonce = "00112233445566778899aabbccddeeff",
            bodySha256Hex = RequestSigner.sha256Hex(body.toByteArray()),
            trivorId = id
        )

    @Test
    fun canonicalString_hasFixedFormat() {
        val lines = canonical().split("\n")
        assertEquals(9, lines.size)
        assertEquals("AEROX-SIG-v1", lines[0])
        assertEquals("POST", lines[1])
        assertEquals("trivor.devteck.de", lines[2])
        assertEquals("/api/v1/messages", lines[3])
        assertEquals("", lines[4])
        assertEquals("1700000000000", lines[5])
        assertEquals("AER-AAAA-BBBB-CCCC", lines[8])
    }

    @Test
    fun sha256Hex_matchesKnownValue() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            RequestSigner.sha256Hex(ByteArray(0))
        )
    }

    @Test
    fun signature_verifiesForUnchangedRequest() {
        val c = canonical()
        val sig = RequestSigner.sign(keys.private, c)
        assertTrue(RequestSigner.verify(keys.public, c, sig))
    }

    @Test
    fun signature_failsWhenBodyTimestampOrIdChanges() {
        val sig = RequestSigner.sign(keys.private, canonical())
        assertFalse(RequestSigner.verify(keys.public, canonical(body = "{\"a\":2}"), sig))
        assertFalse(RequestSigner.verify(keys.public, canonical(ts = 1_700_000_000_001L), sig))
        assertFalse(RequestSigner.verify(keys.public, canonical(id = "AER-0000-0000-0000"), sig))
    }

    @Test
    fun signature_failsWithOtherKey() {
        val other = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val sig = RequestSigner.sign(keys.private, canonical())
        assertFalse(RequestSigner.verify(other.public, canonical(), sig))
    }

    @Test
    fun nonces_areUnique() {
        val set = (1..200).map { RequestSigner.newNonce() }.toSet()
        assertEquals(200, set.size)
        assertNotEquals("", set.first())
    }

    /**
     * Erzeugt eine echte, vom App-Code signierte Anfrage für den Server-Test (test_auth.py).
     * Die Datei landet in app/build/interop_vector.json.
     */
    @Test
    fun writesInteropVectorForServerTests() {
        val body = "{\"recipientId\":\"AER-1111-2222-3333\",\"senderId\":\"x\"}"
        val id = de.devteck.aeroxchat.crypto.AeroxId.fromPublicKey(keys.public)
        val ts = System.currentTimeMillis()
        val nonce = RequestSigner.newNonce()
        val canonical = RequestSigner.canonicalString(
            "POST", "trivor.devteck.de", "/api/v1/messages", "", ts, nonce,
            RequestSigner.sha256Hex(body.toByteArray()), id
        )
        val sig = RequestSigner.sign(keys.private, canonical)
        assertTrue(RequestSigner.verify(keys.public, canonical, sig))
        assertTrue(Regex("^AER-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{4}$").matches(id))
        val out = java.io.File("build/interop_vector.json")
        out.parentFile?.mkdirs()
        out.writeText(
            "{\"id\":\"$id\",\"pub\":\"${java.util.Base64.getEncoder().encodeToString(keys.public.encoded)}\"," +
                "\"ts\":$ts,\"nonce\":\"$nonce\",\"sig\":\"$sig\",\"path\":\"/api/v1/messages\"," +
                "\"query\":\"\",\"body\":${'"'}${body.replace("\"", "\\\"")}${'"'}}"
        )
    }

    @Test
    fun garbageSignature_isRejected() {
        assertFalse(RequestSigner.verify(keys.public, canonical(), "%%%"))
    }
}
