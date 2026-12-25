package de.devteck.aeroxchat

import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import de.devteck.aeroxchat.crypto.AeroxId
import de.devteck.aeroxchat.crypto.ContactNote
import de.devteck.aeroxchat.crypto.ContactQr
import de.devteck.aeroxchat.crypto.DeliveryPass
import de.devteck.aeroxchat.crypto.Invitation
import de.devteck.aeroxchat.crypto.MessageCrypto
import de.devteck.aeroxchat.crypto.SealedEnvelope
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.Signature
import java.util.Base64

class InvitationTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L
    private val identity = MessageCrypto.generateEncryptionKeyPair()
    private val key = Base64.getEncoder().encodeToString(identity.public.encoded)
    private val me = AeroxId.fromPublicKeyBytes(identity.public.encoded)
    private val gen = { id: Long -> Invitation.create(me, id, identity.private) }

    // ---- Kurzform und QR-Code

    @Test
    fun shortFormRoundTrip() {
        repeat(200) { // Führende Nullen in Signatur und Punkt kommen nur manchmal vor
            val own = gen(now + it)
            val p = Invitation.parse(Invitation.encode(own), me, key)!!
            assertEquals(own.id, p.id)
            assertEquals(own.sigB64, p.sigB64)
            assertArrayEquals(Base64.getDecoder().decode(own.publicB64), p.key.encoded)
            assertEquals(own.secretB64, Base64.getEncoder().encodeToString(p.secret))
        }
    }

    @Test
    fun headerMatchesWhatTheServerChecks() {
        val own = gen(now)
        val parts = Invitation.parse(Invitation.encode(own), me, key)!!.header(key).split(".")
        assertEquals(listOf("2", key, "$now"), parts.take(3))
        assertTrue(Signature.getInstance("SHA256withECDSA").run {
            initVerify(identity.public); update("AEROX-INVITE-v1\n$me\n$now".toByteArray()); verify(Base64.getDecoder().decode(parts[3]))
        })
    }

    @Test
    fun wrongOwnerOrChangeIsRejected() {
        val text = Invitation.encode(gen(now))
        val other = MessageCrypto.generateEncryptionKeyPair()
        assertNull(Invitation.parse(text, me, Base64.getEncoder().encodeToString(other.public.encoded)))
        assertNull(Invitation.parse(text, "AER-0000-0000-0000", key))
        assertNull(Invitation.parse((now + 1).toString(36) + "." + text.substringAfter('.'), me, key))
        listOf("", ".", "abc", "abc.def", text.dropLast(4), "-" + text).forEach { assertNull(it, Invitation.parse(it, me, key)) }
    }

    @Test
    fun aPassIsNoInvitation() {
        val pass = DeliveryPass.create(me, now, identity.private)
        assertNull(Invitation.parse(Invitation.encode(pass.copy(secretB64 = gen(now).secretB64)), me, key))
    }

    @Test
    fun qrCarriesInvitationAndStaysReadableForOldVersions() {
        val inv = Invitation.encode(gen(now))
        val text = ContactQr.encode(me, key, inv)
        assertEquals(ContactQr.Result.Full(me, "", key, inv), ContactQr.parse(text))
        val o = org.json.JSONObject(text)
        assertEquals(me, o.getString("id")); assertEquals(key, o.getString("key"))
        // Ohne oder mit kaputter Einladung bleibt es ein normaler Kontakt-Code.
        assertEquals(ContactQr.Result.Full(me, "", key, ""), ContactQr.parse(ContactQr.encode(me, key)))
        assertEquals(ContactQr.Result.Full(me, "", key, ""), ContactQr.parse(ContactQr.encode(me, key, "x" + inv)))
    }

    @Test
    fun qrStaysSmall() {
        val text = ContactQr.encode(me, key, Invitation.encode(gen(now)))
        val v = Encoder.encode(text, ErrorCorrectionLevel.M, mapOf<EncodeHintType, Any>()).version
        assertTrue("${text.length} Zeichen, Version ${v.versionNumber}", v.versionNumber <= 13)
    }

    // ---- Lebensdauer

    @Test
    fun rotatesWeeklyAndForgetsOldKeys() {
        var ring = Invitation.maintain(DeliveryPass.Ring(), now, gen)
        assertEquals(1, ring.passes.size)
        assertEquals(ring, Invitation.maintain(ring, now + 6 * day, gen))
        for (d in 7..70 step 7) ring = Invitation.maintain(ring, now + d * day, gen)
        assertEquals(now + 70 * day, ring.current!!.id)
        assertTrue(ring.passes.all { now + 70 * day - it.id < Invitation.RETAIN_MS })
        // Jeder gezeigte Code bleibt lesbar, solange er gilt und auf dem Server warten kann.
        assertTrue(Invitation.RETAIN_MS >= Invitation.VALID_MS + 7 * day)
        assertTrue(Invitation.isUsable(now, now + 30 * day - 1)); assertFalse(Invitation.isUsable(now, now + 30 * day))
    }

    @Test
    fun newCodeKillsAllOldOnes() {
        val old = Invitation.maintain(DeliveryPass.Ring(), now, gen)
        val ring = Invitation.revoke(old, now + 5, gen)
        assertNull(ring.find(now)); assertEquals(listOf(now + 5), ring.passes.map { it.id })
        assertEquals(now + 5, ring.revokedBefore)
        // Zurückgestellte Uhr: der neue Code liegt trotzdem nicht vor der Sperre.
        assertTrue(Invitation.maintain(ring, now - 30 * day, gen).current!!.id >= ring.revokedBefore)
        assertEquals(ring, DeliveryPass.fromJson(DeliveryPass.toJson(ring)))
    }

    // ---- Unterschriebene Kontaktnachrichten

    private val request = ContactNote.Note(ContactNote.Type.REQUEST, me, key, 77L, "Anna", "[TRIVOR_KEYS3:a:b:1:c]", "QUJD/+==", "abc.def", pass = "[TRIVOR_PASS:1:a:b:c]")

    @Test
    fun noteRoundTrip() {
        val text = ContactNote.encode(request, "AER-1111-2222-3333", identity.private)
        assertEquals(request, ContactNote.open(text, "aer-1111-2222-3333", me))
        val accept = ContactNote.Note(ContactNote.Type.ACCEPT, me, key, 77L, messageId = "m", sealed = "AX5.xx")
        assertEquals(accept, ContactNote.open(ContactNote.encode(accept, "AER-1111-2222-3333", identity.private), "AER-1111-2222-3333", me))
    }

    /** Mit Startpaket und Ausweis in echter Größe muss die Anfrage noch in die feste Hüllengröße passen. */
    @Test
    fun fullRequestFitsTheFixedSize() {
        fun b64(n: Int) = Base64.getEncoder().encodeToString(ByteArray(n) { (it * 7).toByte() })
        val pass = DeliveryPass.text(DeliveryPass.create(me, now, identity.private))
        val n = ContactNote.Note(
            ContactNote.Type.REQUEST, me, key, Long.MAX_VALUE, "ü".repeat(40), "[TRIVOR_KEYS3:${b64(91)}:${b64(91)}:$now:${b64(72)}]",
            b64(2600), Invitation.encode(gen(now)), pass = pass
        )
        val text = ContactNote.encode(n, "AER-1111-2222-3333", identity.private)
        assertTrue("${text.length}", text.toByteArray().size + 200 <= ContactNote.PLAIN_SIZE)
        assertNotNull(DeliveryPass.parse(ContactNote.open(text, "AER-1111-2222-3333", me)!!.pass, me, identity.public))
    }

    @Test
    fun noteCannotBeForgedOrRedirected() {
        val to = "AER-1111-2222-3333"
        val text = ContactNote.encode(request, to, identity.private)
        assertNull(ContactNote.open(text, "AER-9999-2222-3333", me))
        assertNull(ContactNote.open(text, to, "AER-9999-2222-3333"))
        assertNull(ContactNote.open(text.replace("Anna", "Bert"), to, me))
        assertNull(ContactNote.open(text.replace("REQUEST", "CANCEL"), to, me))
        val evil = MessageCrypto.generateEncryptionKeyPair()
        assertNull(ContactNote.open(ContactNote.encode(request, to, evil.private), to, me))
        val evilKey = Base64.getEncoder().encodeToString(evil.public.encoded)
        assertNull(ContactNote.open(ContactNote.encode(request.copy(keyB64 = evilKey), to, evil.private), to, me))
        listOf("", "AXC1.", "AXC1..{}", "AX5.abc").forEach { assertNull(ContactNote.open(it, to, me)) }
    }

    @Test
    fun strangeNamesAreCleaned() {
        assertEquals("Anna", ContactNote.cleanName("  An\u202Ena\n\u0000 "))
        assertEquals(40, ContactNote.cleanName("x".repeat(500)).length)
    }

    @Test
    fun allContactEnvelopesHaveTheSameSize() {
        val own = gen(now); val p = Invitation.parse(Invitation.encode(own), me, key)!!
        fun size(payload: String) = SealedEnvelope.seal(SealedEnvelope.Inner(me, "q1", "text", payload), "", me, p.id, p.key, p.secret, ContactNote.PLAIN_SIZE).length
        val a = size("kurz"); val b = size("x".repeat(7900))
        assertEquals(a, b)
        assertTrue("$a", a in 10_000..16_000)
        assertNotNull(own)
    }
}
