package de.devteck.aeroxchat

import de.devteck.aeroxchat.call.CallCrypto
import de.devteck.aeroxchat.call.CallSignal
import de.devteck.aeroxchat.crypto.Blobs
import de.devteck.aeroxchat.crypto.MessageCrypto
import de.devteck.aeroxchat.crypto.PaddedBody
import de.devteck.aeroxchat.crypto.Ratchet
import de.devteck.aeroxchat.crypto.SealedEnvelope
import org.junit.Assert.*
import org.junit.Test
import org.signal.libsignal.protocol.state.SessionRecord
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class RatchetTest {
    class Mem(val m: MutableMap<String, ByteArray> = mutableMapOf()) : Blobs {
        override fun get(name: String) = m[name]?.copyOf()
        override fun put(name: String, data: ByteArray?) { if (data == null) m.remove(name) else m[name] = data.copyOf() }
        fun names(prefix: String) = m.keys.filter { it.startsWith(prefix) }
        fun copy() = Mem(m.mapValues { it.value.copyOf() }.toMutableMap())
    }

    private val keys = mutableMapOf<String, KeyPair>()
    private var clock = 1_800_000_000_000L
    private val aad = "test".toByteArray()

    private fun aerox(id: String) = keys.getOrPut(id) {
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    }

    /** Jeder Aufruf baut alles neu aus den gespeicherten Bytes auf, wie nach einem App-Neustart. */
    inner class Phone(val id: String, var mem: Mem = Mem()) {
        val r get() = Ratchet(id, mem,
            { d -> Signature.getInstance("SHA256withECDSA").run { initSign(aerox(id).private); update(d); sign() } },
            { c, d, s -> Signature.getInstance("SHA256withECDSA").run { initVerify(aerox(c).public); update(d); verify(s) } },
            { clock })
        fun send(to: Phone, text: String): String {
            return r.seal(to.id, r.content(text.toByteArray(), aad))
        }
        fun read(from: Phone, msg: String): String { val o = r.open(from.id, msg, aad); o.commit(); return String(o.value) }
    }

    private val a = Phone("AER-A")
    private val b = Phone("AER-B")

    private fun connect() { a.r.acceptBundle(b.id, b.r.createBundle(a.id)) }
    private fun talk(rounds: Int = 1) = repeat(rounds) {
        assertEquals("hin$it", b.read(a, a.send(b, "hin$it")))
        assertEquals("her$it", a.read(b, b.send(a, "her$it")))
    }

    @Test fun roundTrip_withRestartBeforeEveryStep() {
        connect(); talk(30)
        assertEquals(4, SessionRecord(a.mem.get("ses_AER-B")!!).sessionVersion)
        assertTrue("Einmal-Schlüssel sind gelöscht", b.mem.names("pre_").isEmpty() && b.mem.names("sig_").isEmpty() && b.mem.names("kem_").isEmpty())
    }

    /** Der Server soll ein Klingeln nicht von einer kurzen Textnachricht unterscheiden können. */
    @Test fun callSignal_looksLikeShortTextMessage() {
        connect(); talk(3)
        val me = "AER-AAAA-BBBB-CCCC"; val you = "AER-DDDD-EEEE-FFFF"
        val key = MessageCrypto.generateEncryptionKeyPair().public
        val secret = ByteArray(32) { 3 }
        val id = java.util.UUID.randomUUID().toString()
        fun shape(type: String, payload: String, body: String) =
            SealedEnvelope.seal(SealedEnvelope.Inner(me, id, type, payload), body, you, 5L, key, secret).split(".").map { it.length }
        val texts = (0 until 40).map {
            val plain = PaddedBody.encode(PaddedBody.Body("Hallo $it", "text", 0L, clock))
            val content = a.r.content(plain, aad)
            val head = a.r.sealHead(b.id, content)
            assertArrayEquals(plain, b.r.open(a.id, Ratchet.PREFIX + head + content.bodyB64, aad).also { o -> o.commit() }.value)
            if (it % 5 == 0) a.read(b, b.send(a, "zurück"))
            shape("text", Ratchet.PREFIX + head, content.bodyB64)
        }.toSet()
        val root = ByteArray(32) { 9 }
        val calls = CallSignal.Type.entries.map {
            val offer = it == CallSignal.Type.OFFER
            val s = CallSignal(it, Base64.getEncoder().encodeToString(ByteArray(16)), clock,
                if (offer) CallCrypto.encode(CallCrypto.newKeyPair().public) else "", if (offer) "a".repeat(56) else "")
            shape(CallSignal.MSG_TYPE, CallSignal.seal(s, root, me, you, id), CallSignal.filler())
        }.toSet() + setOf(shape(CallSignal.MSG_TYPE, CallSignal.seal(CallSignal(CallSignal.Type.OFFER, Base64.getEncoder().encodeToString(ByteArray(16)), clock,
            CallCrypto.encode(CallCrypto.newKeyPair().public), relay = Base64.getEncoder().encodeToString(ByteArray(32))), root, me, you, id), CallSignal.filler()))
        assertEquals(texts, calls)
        assertEquals(1, calls.size)
        assertNotEquals(CallSignal.filler(), CallSignal.filler())
    }

    @Test fun lostAndReorderedMessages() {
        connect(); talk()
        val msgs = (0 until 600).map { a.send(b, "n$it") }
        val arriving = msgs.indices.filter { it % 3 != 0 }.shuffled(java.util.Random(4))
        arriving.forEach { assertEquals("n$it", b.read(a, msgs[it])) }
        talk(3)
        assertEquals("spät", "n0", b.read(a, msgs[0]))
    }

    @Test fun manyLostMessages() {
        connect(); talk()
        repeat(3000) { a.send(b, "weg") }
        assertEquals("da", b.read(a, a.send(b, "da"))); talk()
    }

    @Test fun duplicateIsDetected() {
        connect()
        val m = a.send(b, "x"); b.read(a, m)
        assertThrows(Ratchet.Duplicate::class.java) { b.read(a, m) }
        talk()
        val n = a.send(b, "y"); b.read(a, n)
        assertThrows(Ratchet.Duplicate::class.java) { b.read(a, n) }
    }

    @Test fun crashBeforeSaving_resendStillReadable() {
        connect()
        val first = a.send(b, "eins")
        b.r.open(a.id, first, aad) // Absturz: kein commit
        assertEquals("eins", b.read(a, first)); talk()
        val m = a.send(b, "zwei")
        b.r.open(a.id, m, aad)
        assertEquals("zwei", b.read(a, m)); talk()
    }

    @Test fun bothStartAtTheSameTime() {
        val fromA = a.r.createBundle(b.id); val fromB = b.r.createBundle(a.id)
        a.r.acceptBundle(b.id, fromB); b.r.acceptBundle(a.id, fromA)
        val a1 = a.send(b, "a1"); val b1 = b.send(a, "b1"); val a2 = a.send(b, "a2"); val b2 = b.send(a, "b2")
        assertEquals("b2", a.read(b, b2)); assertEquals("a1", b.read(a, a1))
        assertEquals("b1", a.read(b, b1)); assertEquals("a2", b.read(a, a2))
        talk(5)
    }

    @Test fun reinstall_newBundleRepairsChat_andPendingContentIsRewrapped() {
        connect(); talk(3)
        val pending = a.r.content("wichtig".toByteArray(), aad)
        val lost = a.r.seal(b.id, pending)
        b.mem = Mem(); clock += 1000
        assertThrows(Ratchet.NeedBundle::class.java) { b.read(a, lost) }
        a.r.acceptBundle(b.id, b.r.createBundle(a.id))
        // Der alte Umschlag bleibt unlesbar, der aufgehobene Inhalt wird neu verpackt.
        assertThrows(Exception::class.java) { b.read(a, lost) }
        val again = a.r.seal(b.id, Ratchet.unpack(pending.pack()))
        assertEquals("wichtig", b.read(a, again)); talk(3)
    }

    @Test fun stolenKeys_doNotOpenOldMessages_andChatHeals() {
        connect(); talk(2)
        val old = a.send(b, "alt"); b.read(a, old)
        val thief = Phone(b.id, b.mem.copy())
        assertThrows(Exception::class.java) { thief.read(a, old) }
        // Direkt nach dem Diebstahl liest der Dieb noch mit, nach einem Hin und Her nicht mehr.
        val m1 = a.send(b, "gleich danach")
        assertEquals("gleich danach", thief.read(a, m1)); b.read(a, m1)
        talk(2)
        assertThrows(Exception::class.java) { thief.read(a, a.send(b, "geheilt")) }
    }

    @Test fun foreignOrOldSignatureIsRejected() {
        val mallory = Phone("AER-M")
        assertThrows(Ratchet.Rejected::class.java) { a.r.acceptBundle(b.id, mallory.r.createBundle(a.id)) }
        assertFalse(a.r.hasSession(b.id))
        val oldBundle = b.r.createBundle(a.id)
        b.mem = Mem(); clock += 1000
        connect()
        assertThrows(Ratchet.Rejected::class.java) { a.r.acceptBundle(b.id, oldBundle) }
        talk()
    }

    @Test fun tamperingFails_andOriginalStaysReadable() {
        connect(); talk()
        val m = a.send(b, "echt")
        val raw = Base64.getDecoder().decode(m.substring(4))
        for (i in raw.indices step 7) {
            val bad = "AX5." + Base64.getEncoder().encodeToString(raw.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() })
            assertThrows("Byte $i", Exception::class.java) { b.read(a, bad) }
        }
        assertThrows(Exception::class.java) { b.r.open(a.id, m, "andere-id".toByteArray()) }
        assertEquals("echt", b.read(a, m))
    }

    @Test fun noAnswerForAMonth_needsNewBundle() {
        connect(); a.send(b, "hallo?")
        clock += 31L * 24 * 3600 * 1000
        assertFalse(a.r.hasSession(b.id))
        assertThrows(Ratchet.NeedBundle::class.java) { a.send(b, "noch da?") }
        connect(); talk()
    }

    @Test fun measure() {
        println("MESSUNG Startpaket ${b.r.createBundle(a.id).size} Bytes")
        connect()
        fun over(p: Phone, q: Phone): Int = p.send(q, "").let { m -> q.read(p, m); Base64.getDecoder().decode(m.substring(4)).size }
        println("MESSUNG erste Nachricht ${over(a, b)}")
        val s = (1..100).flatMap { listOf(over(b, a), over(a, b)) }
        println("MESSUNG Aufschlag min ${s.min()} max ${s.max()} schnitt ${s.average().toInt()}")
        println("MESSUNG Sitzung gespeichert ${a.mem.get("ses_AER-B")!!.size} Bytes")
        val big = ByteArray(40 * 1024 * 1024)
        val t = System.nanoTime(); val c = a.r.seal(b.id, a.r.content(big, aad)); val u = System.nanoTime()
        assertEquals(big.size, b.r.open(a.id, c, aad).value.size)
        println("MESSUNG 40 MB: senden ${(u - t) / 1_000_000} ms, lesen ${(System.nanoTime() - u) / 1_000_000} ms, Faktor ${c.length.toDouble() / big.size}")
    }

    @Test fun oldBundleCannotBeReplayed() {
        val old = b.r.createBundle(a.id)
        a.r.acceptBundle(b.id, old); talk(2)
        assertThrows(Ratchet.Rejected::class.java) { a.r.acceptBundle(b.id, old) }
        talk(2)
        // Zwei Pakete in derselben Millisekunde sind trotzdem unterscheidbar.
        a.r.acceptBundle(b.id, b.r.createBundle(a.id)); talk(2)
    }

    @Test fun packedContent_survivesStorage_andIsRecognised() {
        val c = a.r.content("Inhalt".toByteArray(), aad)
        val packed = c.pack()
        assertTrue(Ratchet.isPacked(packed) && !MessageCrypto.isSealed(packed))
        val back = Ratchet.unpack(packed)
        assertArrayEquals(c.key, back.key); assertEquals(c.bodyB64, back.bodyB64)
        connect()
        // Mehrfach verpackt: jedes Exemplar ist anders und lesbar.
        val x = a.r.seal(b.id, back); val y = a.r.seal(b.id, back)
        assertNotEquals(x, y); assertTrue(MessageCrypto.isSealed(x))
        assertEquals("Inhalt", b.read(a, y)); assertEquals("Inhalt", b.read(a, x))
    }

    @Test fun everyLengthIsReadable() {
        connect(); talk()
        for (n in 0..40) assertEquals("x".repeat(n), b.read(a, a.send(b, "x".repeat(n))))
    }

    @Test fun commitAfterForget_doesNotBringSessionBack() {
        connect()
        val phone = b.r
        val opened = phone.open(a.id, a.send(b, "ich lösche dich"), aad)
        phone.forget(a.id)
        opened.commit()
        assertFalse(phone.hasSession(a.id))
        assertTrue(b.mem.m.keys.none { it.contains(a.id) } && b.mem.names("kem_").isEmpty())
    }

    @Test fun commitNeverOverwritesNewerSendState() {
        connect(); talk()
        val phone = b.r
        val opened = phone.open(a.id, a.send(b, "eins"), aad)
        val m1 = phone.seal(a.id, phone.content("zwei".toByteArray(), aad))
        opened.commit() // zu spät: darf den Sendestand nicht zurückdrehen
        val m2 = phone.seal(a.id, phone.content("drei".toByteArray(), aad))
        assertEquals("zwei", a.read(b, m1)); assertEquals("drei", a.read(b, m2)); talk()
    }

    @Test fun afterReset_messagesInFlightStayReadable() {
        connect(); talk(2)
        val before = b.send(a, "unterwegs")
        a.r.acceptBundle(b.id, b.r.createBundle(a.id))
        assertEquals("unterwegs", a.read(b, before)); talk(2)
    }
}
