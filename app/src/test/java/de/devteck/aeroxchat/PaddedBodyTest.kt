package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.MessageCrypto
import de.devteck.aeroxchat.crypto.PaddedBody
import de.devteck.aeroxchat.crypto.PaddedBody.Body
import de.devteck.aeroxchat.util.Caps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import kotlin.random.Random

class PaddedBodyTest {
    @Test
    fun writtenTimeTravelsBehindTheContent() {
        val body = Body(Base64.getEncoder().encodeToString("Hallo".toByteArray()), "text", 0L, 1_790_000_000_123L)
        val data = PaddedBody.encode(body)
        assertEquals(1024, data.size)
        assertEquals(body, PaddedBody.decode(data))
        // Bis 2.4.0 kommen dort nur Nullen. Diese Versionen lesen auch nur bis zum Ende des Inhalts.
        assertEquals(0L, PaddedBody.decode(PaddedBody.encode(body.copy(sentAt = 0L))).sentAt)
        // Randfall: genau kein Platz mehr hinter dem Inhalt.
        for (n in 990..1024) Body(Base64.getEncoder().encodeToString(ByteArray(n) { 1 }), "text", 0L, 7L).let {
            assertEquals(it, PaddedBody.decode(PaddedBody.encode(it)))
            assertEquals(0L, PaddedBody.decode(PaddedBody.encode(it.copy(sentAt = 0L))).sentAt)
        }
    }

    private val alice = MessageCrypto.generateEncryptionKeyPair()
    private val alicePre = MessageCrypto.generateEncryptionKeyPair()
    private val bobPre = MessageCrypto.generateEncryptionKeyPair()
    private val aad = MessageCrypto.aad("AER-1", "AER-2", "m1", "text")

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    private fun b64(text: String): String = b64(text.toByteArray())

    private fun seal(body: Body) = MessageCrypto.sealV3(
        PaddedBody.encode(body), aad, 7L, bobPre.public, 9L, alicePre.public, alice.private, padded = true
    )

    private fun open(blob: String) = MessageCrypto.openV3(blob, aad, { if (it == 7L) bobPre.private else null }, alice.public)

    @Test
    fun sizesAreCoarseAndNeverTooSmall() {
        assertEquals(1024, PaddedBody.paddedSize(1))
        assertEquals(1024, PaddedBody.paddedSize(1024))
        assertEquals(2048, PaddedBody.paddedSize(1025))
        assertEquals(65536, PaddedBody.paddedSize(40_000))
        assertEquals(65536, PaddedBody.paddedSize(65536))
        var last = 0
        for (n in 1..3_000_000 step 37) {
            val p = PaddedBody.paddedSize(n)
            assertTrue("$n", p >= n && p >= last)
            assertEquals("Stufe bleibt stabil", p, PaddedBody.paddedSize(p))
            if (n > 65536) assertTrue("$n: $p", p <= n * 1.07)
            last = p
        }
    }

    @Test
    fun largestMediaStaysBelowTheServerLimit() {
        val sealed = PaddedBody.paddedSize(40 * 1024 * 1024 + 100) / 3L * 4 + 1000
        assertTrue(sealed < 80L * 1024 * 1024)
    }

    @Test
    fun shortAndLongTextLookTheSame() {
        val sizes = listOf("Ja", "Heute Abend um acht am Bahnhof, bring bitte die Schlüssel mit.", "x".repeat(900))
            .map { seal(Body(b64(it), "text", 0)).length }
        // Die Signatur schwankt um wenige Bytes, unabhängig vom Inhalt.
        assertTrue("$sizes", sizes.max() - sizes.min() <= 8)
    }

    @Test
    fun roundTripKeepsEverything() {
        listOf(
            Body(b64("Hallo äöü"), "text", 0),
            Body("", "text", 0),
            Body(b64(Random(1).nextBytes(200_001)), "video_once", 0),
            Body(b64(Random(2).nextBytes(50_000)), "audio", 12_345),
            Body("kein base64 ü", "text", 0),
            Body("QQ", "text", 0),     // ohne Füllzeichen
            Body("QR==", "text", 0),   // dekodierbar, aber anders geschrieben
            Body("QUJD\nQUJD", "text", 0)
        ).forEach { assertEquals(it, PaddedBody.decode(open(seal(it)).plain)) }
    }

    @Test
    fun base64IsSentAsRawBytes() {
        val body = Body(b64(Random(3).nextBytes(3_000_000)), "image", 0)
        val before = MessageCrypto.sealV3(body.payloadB64.toByteArray(), aad, 7L, bobPre.public, 9L, alicePre.public, alice.private)
        assertTrue(seal(body).length < before.length * 0.85)
    }

    @Test
    fun envelopeHidesTheType() {
        listOf("text", "image", "video", "audio", "image_once", "video_once").forEach { assertEquals("text", PaddedBody.outerType(it)) }
        assertEquals("receipt", PaddedBody.outerType("receipt"))
    }

    @Test
    fun versionCannotBeSwapped() {
        val v4 = seal(Body(b64("x"), "text", 0))
        val v3 = MessageCrypto.sealV3("x".toByteArray(), aad, 7L, bobPre.public, 9L, alicePre.public, alice.private)
        assertTrue(MessageCrypto.isSealed(v4) && MessageCrypto.isSealed(v3))
        assertThrows(MessageCrypto.DecryptException::class.java) { open("AX3." + v4.substring(4)) }
        assertThrows(MessageCrypto.DecryptException::class.java) { open("AX4." + v3.substring(4)) }
        // Auch mit angepasster Versionsnummer im Kopf: Sie ist mit signiert.
        val data = Base64.getDecoder().decode(v4.substring(4)).also { it[0] = 3 }
        assertThrows(MessageCrypto.DecryptException::class.java) { open("AX3." + b64(data)) }
        assertEquals("x", String(open(v3).plain))
    }

    @Test
    fun brokenBodiesAreRejected() {
        val ok = PaddedBody.encode(Body(b64("x"), "text", 0))
        val badSizes = listOf(ByteArray(0), ByteArray(5), ByteArray(1024) { -1 }, ok.copyOf(10))
        badSizes.forEach { assertThrows(MessageCrypto.DecryptException::class.java) { PaddedBody.decode(it) } }
        val hugeLength = ok.copyOf().also { it[14] = 127 } // Länge des Inhalts beginnt nach 1+1+4+8 Bytes
        assertThrows(MessageCrypto.DecryptException::class.java) { PaddedBody.decode(hugeLength) }
    }

    @Test
    fun capsAreParsedAndLimited() {
        assertTrue(Caps.readsV4(Caps.text()))
        assertTrue(Caps.readsV4("[TRIVOR_CAPS:5]"))
        assertTrue(Caps.readsV5(Caps.text()))
        assertFalse(Caps.readsV5("[TRIVOR_CAPS:4]"))
        listOf("[TRIVOR_CAPS:3]", "[TRIVOR_CAPS:]", "[TRIVOR_CAPS:x]", "[TRIVOR_CAPS:4", "Hallo").forEach { assertFalse(it, Caps.readsV4(it)) }
        // Ältere Versionen verwerfen unbekannte Texte mit diesem Anfang still.
        assertTrue(Caps.text().startsWith("[TRIVOR_"))
        val now = 1_800_000_000_000L
        assertTrue(Caps.isDue(0L, now))
        assertFalse(Caps.isDue(now - 1000, now))
        assertTrue(Caps.isDue(now - 25 * 3_600_000L, now))
        assertTrue(Caps.isDue(now + 1000, now))
    }
}
