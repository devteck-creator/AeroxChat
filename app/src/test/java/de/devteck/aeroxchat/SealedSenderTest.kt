package de.devteck.aeroxchat

import de.devteck.aeroxchat.crypto.AeroxId
import de.devteck.aeroxchat.crypto.Blobs
import de.devteck.aeroxchat.crypto.ArrivalProof
import de.devteck.aeroxchat.crypto.DeliveryPass
import de.devteck.aeroxchat.crypto.E2ee
import de.devteck.aeroxchat.crypto.MessageCrypto
import de.devteck.aeroxchat.crypto.Passes
import de.devteck.aeroxchat.crypto.Ratchet
import de.devteck.aeroxchat.crypto.SealedEnvelope
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.network.SendError
import de.devteck.aeroxchat.util.Outbox
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.Signature
import java.util.Base64

class SealedSenderTest {
    private val day = 24L * 60 * 60 * 1000
    private val identity: KeyPair = MessageCrypto.generateEncryptionKeyPair()
    private val me = AeroxId.fromPublicKeyBytes(identity.public.encoded)
    private fun gen(id: Long) = DeliveryPass.create(me, id, identity.private)
    private fun own(p: DeliveryPass.Own) = SealedEnvelope.Own(
        MessageCrypto.publicKeyFromX509(p.publicB64), MessageCrypto.privateKeyFromPkcs8(p.privateB64), Base64.getDecoder().decode(p.secretB64)
    )
    private val inner = SealedEnvelope.Inner("AER-AAAA-BBBB-CCCC", "nummer-1", "receipt", "AX5.abcd")
    private fun seal(p: DeliveryPass.Own, i: SealedEnvelope.Inner = inner, body: String = "SW5oYWx0", to: String = me) =
        SealedEnvelope.seal(i, body, to, p.id, MessageCrypto.publicKeyFromX509(p.publicB64), Base64.getDecoder().decode(p.secretB64))

    // ---- Hülle

    @Test
    fun envelopeRoundTrip() {
        val p = gen(5L)
        val text = seal(p)
        val o = SealedEnvelope.open(text, me.lowercase()) { if (it == 5L) own(p) else null }
        assertEquals(inner, o.inner)
        assertEquals("SW5oYWx0", text.substring(o.bodyAt))
        assertEquals(-1, SealedEnvelope.open(seal(p, body = ""), me) { own(p) }.bodyAt)
    }

    @Test
    fun questionTravelsInsideAndOlderVersionsSendNone() {
        val p = gen(5L)
        val root = ByteArray(32) { 7 }
        val asked = inner.copy(ask = ArrivalProof.ask(root, inner.messageId))
        assertEquals(asked, SealedEnvelope.open(seal(p, asked), me) { own(p) }.inner)
        assertEquals("", SealedEnvelope.open(seal(p), me) { own(p) }.inner.ask)
        // Mit oder ohne Bitte um Bestätigung: gleich lang, bei jeder Kopfgröße.
        for (n in 100..1200 step 7) {
            val i = inner.copy(payload = "x".repeat(n))
            assertEquals(seal(p, i.copy(ask = ArrivalProof.none())).length, seal(p, i.copy(ask = asked.ask)).length)
        }
    }

    @Test
    fun arrivalProofNeedsTheSharedKey() {
        val root = ByteArray(32) { 7 }
        val other = ByteArray(32) { 8 }
        val ask = ArrivalProof.ask(root, "nummer-1")
        val proof = ArrivalProof.proof(root, "nummer-1")
        assertTrue(ArrivalProof.same(ask, ArrivalProof.ask(root, "nummer-1")))
        // Aus der Frage folgt die Antwort nicht, und jede gilt nur für eine Nachricht und einen Kontakt.
        listOf(proof, ArrivalProof.ask(other, "nummer-1"), ArrivalProof.ask(root, "nummer-2"), ArrivalProof.none(), "").forEach { assertFalse(ArrivalProof.same(ask, it)) }
        assertFalse(ArrivalProof.same("", ""))
        listOf(ask, proof, ArrivalProof.none()).forEach { assertTrue(it.matches(Regex("[0-9a-f]{32}"))) } // so erwartet es der Server
    }

    @Test
    fun nothingAboutTheSenderIsReadable() {
        val text = seal(gen(5L))
        val raw = String(Base64.getDecoder().decode(text.removePrefix("AX6.").substringBefore('.')), Charsets.ISO_8859_1)
        listOf("AER-AAAA", "nummer-1", "receipt", "AX5.abcd").forEach { assertFalse(text.contains(it)); assertFalse(raw.contains(it)) }
        // Kurze Kopfdaten sind alle gleich lang, egal ob Nachricht oder Bestätigung.
        assertEquals(text.length, seal(gen(5L), inner.copy(msgType = "text", payload = "AX5." + "x".repeat(300))).length)
    }

    @Test
    fun wrongKeySecretRecipientOrChangeFails() {
        val p = gen(5L); val other = gen(5L)
        val text = seal(p)
        fun fails(t: String, to: String = me, key: SealedEnvelope.Own? = own(p)) =
            assertThrows(MessageCrypto.DecryptException::class.java) { SealedEnvelope.open(t, to) { key } }
        fails(text, key = null)
        fails(text, key = own(other))
        fails(text, key = SealedEnvelope.Own(own(p).publicKey, own(p).privateKey, ByteArray(32)))
        fails(text, to = "AER-0000-0000-0000")
        val c = text.toCharArray().also { it[300] = if (it[300] == 'A') 'B' else 'A' }
        fails(String(c))
        listOf("AX6.", "AX6.x", "AX6..", "AX6.!!.x", "AX5.abc", "").forEach { fails(it) }
    }

    @Test
    fun outerIdIsStableButUnlinkable() {
        val s = ByteArray(32) { 1 }
        val id = SealedEnvelope.outerId("AER-A", "m1", s)
        assertTrue(Regex("[0-9a-f]{32}").matches(id))
        assertEquals(id, SealedEnvelope.outerId("aer-a", "m1", s))
        assertEquals(4, setOf(id, SealedEnvelope.outerId("AER-B", "m1", s), SealedEnvelope.outerId("AER-A", "m2", s), SealedEnvelope.outerId("AER-A", "m1", ByteArray(32))).size)
    }

    // ---- Zusammenspiel mit AX5: Kopf in der Hülle, Inhalt außerhalb

    private class Mem : Blobs {
        val m = HashMap<String, ByteArray>()
        override fun get(name: String) = m[name]
        override fun put(name: String, data: ByteArray?) { if (data == null) m.remove(name) else m[name] = data }
    }

    @Test
    fun ratchetMessageThroughTheEnvelope() {
        val keys = mapOf("A" to MessageCrypto.generateEncryptionKeyPair(), "B" to MessageCrypto.generateEncryptionKeyPair())
        fun ratchet(id: String) = Ratchet(
            id, Mem(),
            { d -> Signature.getInstance("SHA256withECDSA").run { initSign(keys.getValue(id).private); update(d); sign() } },
            { c, d, s -> Signature.getInstance("SHA256withECDSA").run { initVerify(keys.getValue(c).public); update(d); verify(s) } }
        )
        val a = ratchet("A"); val b = ratchet("B")
        a.acceptBundle("B", b.createBundle("B").let { b.createBundle("A") })
        val aad = "aad".toByteArray(); val p = gen(9L)
        listOf(1, 1000, 300_000).forEach { size ->
            val plain = ByteArray(size) { it.toByte() }
            val content = a.content(plain, aad)
            val text = seal(p, SealedEnvelope.Inner("A", "m$size", "text", Ratchet.PREFIX + a.sealHead("B", content)), content.bodyB64)
            val o = SealedEnvelope.open(text, me) { own(p) }
            val r = b.open("A", o.inner.payload, text, o.bodyAt, aad)
            assertArrayEquals(plain, r.value)
            r.commit()
            assertThrows(Ratchet.Duplicate::class.java) { b.open("A", o.inner.payload, text, o.bodyAt, aad) }
        }
        // Fremder Inhalt unter einem echten Kopf wird erkannt, das Original bleibt danach lesbar.
        val c1 = a.content("echt".toByteArray(), aad); val c2 = a.content("falsch".toByteArray(), aad)
        val head = Ratchet.PREFIX + a.sealHead("B", c1)
        assertThrows(Ratchet.Rejected::class.java) { b.open("A", head, c2.bodyB64, 0, aad) }
        assertThrows(Ratchet.Rejected::class.java) { b.open("A", "AX5." + "AAAA", c1.bodyB64, 0, aad) }
        assertArrayEquals("echt".toByteArray(), b.open("A", head, c1.bodyB64, 0, aad).value)
    }

    // ---- Ausweis

    @Test
    fun passTextRoundTripAndForgery() {
        val p = gen(1_000L)
        val peer = DeliveryPass.parse(DeliveryPass.text(p), me, identity.public)!!
        assertEquals(DeliveryPass.Peer(1_000L, p.sigB64, p.publicB64, p.secretB64), peer)
        val evil = MessageCrypto.generateEncryptionKeyPair()
        assertNull(DeliveryPass.parse(DeliveryPass.text(p), me, evil.public))
        assertNull(DeliveryPass.parse(DeliveryPass.text(p), "AER-0000-0000-0000", identity.public))
        assertNull(DeliveryPass.parse(DeliveryPass.text(p.copy(id = 2_000L)), me, identity.public))
        assertNull(DeliveryPass.parse("[TRIVOR_PASS:1:2]", me, identity.public))
        assertNull(DeliveryPass.parse("Hallo", me, identity.public))
        assertEquals(1_000L, DeliveryPass.parseOk(DeliveryPass.okText(1_000L)))
        assertNull(DeliveryPass.parseOk("[TRIVOR_PASS_OK:x]"))
    }

    @Test
    fun rotationAndRetention() {
        val t = 100 * day
        var r = DeliveryPass.maintain(DeliveryPass.Ring(), t, ::gen)
        assertEquals(t, r.current!!.id)
        assertEquals(r, DeliveryPass.maintain(r, t + 13 * day, ::gen))
        r = DeliveryPass.maintain(r, t + 14 * day, ::gen)
        assertEquals(listOf(t, t + 14 * day), r.passes.map { it.id })
        r = DeliveryPass.maintain(r, t + 53 * day, ::gen)
        assertFalse(r.passes.any { it.id == t })
        // Was noch gültig ist, muss auch nach 7 Tagen Warteschlange lesbar sein.
        assertTrue(DeliveryPass.VALID_MS + 7 * day < DeliveryPass.RETAIN_MS)
        assertTrue(DeliveryPass.isUsable(t, t + 44 * day)); assertFalse(DeliveryPass.isUsable(t, t + 45 * day)); assertFalse(DeliveryPass.isUsable(0L, 1L))
        assertEquals(r, DeliveryPass.fromJson(DeliveryPass.toJson(r)))
    }

    @Test
    fun clockSetBackDoesNotLockEveryoneOut() {
        val wrong = DeliveryPass.maintain(DeliveryPass.Ring(), 500 * day, ::gen)
        val fixed = DeliveryPass.maintain(wrong, 100 * day, ::gen)
        assertEquals(listOf(100 * day), fixed.passes.map { it.id })
    }

    @Test
    fun revokeBlocksOldAfterGrace() {
        val t = 100 * day
        val r = DeliveryPass.revoke(DeliveryPass.maintain(DeliveryPass.Ring(), t, ::gen), t, ::gen)
        assertEquals(2, r.passes.size) // Wartendes bleibt lesbar
        assertTrue(r.current!!.id > t)
        assertEquals(0L, DeliveryPass.minimum(r, t + 60_000L))
        assertEquals(r.current!!.id, DeliveryPass.minimum(r, t + DeliveryPass.GRACE_MS))
        assertEquals(0L, DeliveryPass.minimum(DeliveryPass.Ring(), t))
    }

    @Test
    fun distributionStopsWhenConfirmed() {
        assertTrue(DeliveryPass.isDue(5L, 0L, 0L, 0L, day))
        assertFalse(DeliveryPass.isDue(5L, 0L, 5L, day, day + 1000))
        assertTrue(DeliveryPass.isDue(5L, 0L, 5L, day, 2 * day))
        assertFalse(DeliveryPass.isDue(5L, 5L, 5L, day, 9 * day))
        assertTrue(DeliveryPass.isDue(6L, 5L, 5L, 9 * day, 9 * day))
    }

    // ---- Weg

    private fun contact() = Contact(id = "1", name = "B", trivorId = me, publicKeyBase64 = Base64.getEncoder().encodeToString(identity.public.encoded))

    @Test
    fun neverBackToOpenSender() {
        val now = 100 * day
        assertEquals(Passes.Route.OPEN, Passes.route(null, now))
        assertEquals(Passes.Route.OPEN, Passes.route(contact(), now))
        assertEquals(Passes.Route.SEALED, Passes.route(contact().copy(sealedSender = true, passId = now), now))
        assertEquals(Passes.Route.WAIT, Passes.route(contact().copy(sealedSender = true, passId = 0L), now))
        assertEquals(Passes.Route.WAIT, Passes.route(contact().copy(sealedSender = true, passId = now - 46 * day), now))
    }

    @Test
    fun wrappedEnvelopeCarriesNoSender() {
        val p = gen(System.currentTimeMillis())
        val c = contact().copy(sealedSender = true, passId = p.id, passSig = p.sigB64, passKeyBase64 = p.publicB64, passSecretBase64 = p.secretB64)
        val env = EncryptedMessageEnvelope("m1", "AER-AAAA-BBBB-CCCC", me, "AX5C.x", "", "", msgType = "receipt", durationMs = 9L)
        val w = Passes.wrap(c, env, "AX5.kopf", "SW5oYWx0")
        assertEquals("", w.senderId); assertEquals("text", w.msgType); assertEquals(0L, w.durationMs)
        assertNotEquals("m1", w.messageId)
        assertEquals(w.messageId, Passes.wrap(c, env, "AX5.neu", "SW5oYWx0").messageId)
        assertEquals("1.${c.publicKeyBase64}.${p.id}.${p.sigB64}", w.pass)
        assertTrue(w.pass.length <= 1024)
        // Die Warteschlange behält den Ausweis.
        val back = Outbox.fromJson(Outbox.toJson(listOf(Outbox.Entry(w, null, null, 1L, 1, 2L)))).single().envelope
        assertNull(back.unwrapped)
        val both = Outbox.fromJson(Outbox.toJson(listOf(Outbox.Entry(w.copy(unwrapped = env), null, null, 1L, 1, 2L)))).single().envelope
        assertEquals(env.messageId, both.unwrapped!!.messageId); assertEquals(env.encryptedPayloadBase64, both.unwrapped.encryptedPayloadBase64)
        assertEquals("receipt", both.unwrapped.msgType)
        assertEquals(w.pass, back.pass); assertEquals(w.encryptedPayloadBase64, back.encryptedPayloadBase64)
    }

    @Test
    fun rejectionAndRequestPauses() {
        assertEquals(SendError.PASS_REJECTED, SendError.fromHttp(403, "{\"detail\":\"pass_rejected\"}"))
        assertEquals(SendError.OTHER, SendError.fromHttp(403, "{\"detail\":\"forbidden\"}"))
        assertEquals(listOf(1L, 2L, 4L, 32L, 60L, 60L), listOf(0, 1, 2, 5, 6, 99).map { E2ee.keyRequestGap(it) / 60_000L })
    }
}
