package de.devteck.aeroxchat

import de.devteck.aeroxchat.call.*
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

class CallTest {
    private val a = "AER-AAAA-0000-0001"
    private val b = "AER-BBBB-0000-0002"
    private fun rnd(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
    private fun b64(x: ByteArray) = Base64.getEncoder().encodeToString(x)
    private val root = rnd(32)

    // ---- Anruf-Schlüssel -------------------------------------------------------------------------------------

    @Test fun keyExchange_ends_andBothHaveTheSameRoot() {
        var ka = CallKey.create(rnd(32))
        var kb = CallKey.create(rnd(32))
        val r1 = CallKey.receive(kb, ka.text())!!
        kb = r1.key
        assertTrue(r1.answer); assertFalse(kb.ready)
        val r2 = CallKey.receive(ka, kb.text())!!
        ka = r2.key
        assertTrue(r2.answer); assertTrue(ka.ready)
        val r3 = CallKey.receive(kb, ka.text())!!
        kb = r3.key
        assertTrue(r3.answer); assertTrue(kb.ready)
        val r4 = CallKey.receive(ka, kb.text())!!
        assertFalse(r4.answer); assertEquals(ka, r4.key)
        assertArrayEquals(ka.root(a, b), kb.root(b, a))
        assertArrayEquals(ka.root(a, b), ka.root(a.lowercase() + " ", b))
        assertFalse(ka.root(a, b).contentEquals(ka.root(a, "AER-CCCC-0000-0003")))
    }

    @Test fun keyExchange_startedByBothAtOnce() {
        val ka = CallKey.create(rnd(32)); val kb = CallKey.create(rnd(32))
        val a1 = CallKey.receive(ka, kb.text())!!; val b1 = CallKey.receive(kb, ka.text())!!
        assertTrue(a1.answer && b1.answer)
        val a2 = CallKey.receive(a1.key, b1.key.text())!!; val b2 = CallKey.receive(b1.key, a1.key.text())!!
        assertTrue(a2.key.ready && b2.key.ready)
        assertFalse(CallKey.receive(a2.key, b2.key.text())!!.answer || CallKey.receive(b2.key, a2.key.text())!!.answer)
    }

    /** Zwei Handys mit Leitung. [lost]: diese Mitteilungen (gezählt ab 1) kommen nie an. Rückgabe: Zahl der Mitteilungen. */
    private fun talk(k: Array<CallKey>, first: List<Int>, lost: Set<Int> = emptySet(), swap: Boolean = false): Int {
        val line = ArrayDeque(first.map { it to k[it].ask() })
        var n = 0
        while (line.isNotEmpty()) {
            assertTrue("hört nicht auf", ++n < 20)
            val (from, text) = if (swap) line.removeLast() else line.removeFirst()
            if (n in lost) continue
            val r = CallKey.receive(k[1 - from], text)!!
            k[1 - from] = r.key
            if (r.answer) line.addLast((1 - from) to r.key.text())
        }
        return n
    }

    @Test fun keyExchange_lostMessage_healsWhenOneSideAsksAgain() {
        for (first in listOf(listOf(0), listOf(0, 1))) for (lost in 1..5) {
            val k = arrayOf(CallKey.create(rnd(32)), CallKey.create(rnd(32)))
            talk(k, first, setOf(lost))
            // Wer noch nicht fertig ist, fragt noch einmal, wie nach dem Tippen auf „Anrufen“.
            for (i in 0..1) if (!k[i].ready) talk(k, listOf(i))
            assertTrue("$first, verloren $lost: ${k[0].ready} ${k[1].ready}", k[0].ready && k[1].ready)
            assertArrayEquals(k[0].root(a, b), k[1].root(b, a))
        }
    }

    /** Hängt nur eine Seite und der Kontakt hat noch die Fassung davor, reicht das Update auf dieser Seite. */
    @Test fun keyExchange_healsWithPreviousVersion() {
        val x = CallKey.create(rnd(32)); val y = CallKey.create(rnd(32))
        var stuck = x.copy(peer = y.mine); var old = y.copy(peer = x.mine, acked = true)
        // Fassung davor: bestätigt nur, wer gerade einen Prüfwert schickt, und antwortet nur ohne ihn.
        fun previous(proof: Boolean): Boolean { old = old.copy(acked = proof); return !proof }
        assertTrue(previous(stuck.ask() == stuck.text()))
        val r = CallKey.receive(stuck, old.text())!!; stuck = r.key
        assertTrue(r.answer && stuck.ready)
        assertFalse(previous(!stuck.text().endsWith(":-]")))
        assertTrue(old.ready)
    }

    @Test fun keyExchange_messagesInWrongOrder_bothEndReady() {
        val k = arrayOf(CallKey.create(rnd(32)), CallKey.create(rnd(32)))
        val early = k[1].text()
        talk(k, listOf(0))
        assertTrue(k[0].ready && k[1].ready)
        val late = CallKey.receive(k[0], early)!! // Die erste Mitteilung war länger unterwegs als alle späteren.
        k[0] = late.key
        if (late.answer) k[1] = CallKey.receive(k[1], late.key.text())!!.key
        assertTrue("${k[0].ready} ${k[1].ready}", k[0].ready && k[1].ready)
        val both = arrayOf(CallKey.create(rnd(32)), CallKey.create(rnd(32)))
        talk(both, listOf(0, 1), swap = true)
        assertTrue(both[0].ready && both[1].ready)
    }

    @Test fun keyExchange_peerStartsOver() {
        val old = CallKey.create(rnd(32)).copy(peer = b64(rnd(32)), acked = true)
        val r = CallKey.receive(old, CallKey.create(rnd(32)).text())!!
        assertTrue(r.answer); assertFalse(r.key.ready)
    }

    @Test fun keyMessage_rejectsGarbageAndOwnHalf() {
        val k = CallKey.create(rnd(32))
        listOf("", "[TRIVOR_CALLKEY:]", "[TRIVOR_CALLKEY:1:abc:-]", "[TRIVOR_CALLKEY:1:${b64(rnd(16))}:-]", "[TRIVOR_CALLKEY:0:${b64(rnd(32))}:-]", k.text())
            .forEach { assertNull(it, CallKey.receive(k, it)) }
        assertNotNull("neuere Fassung mit Zusatz", CallKey.receive(k, "[TRIVOR_CALLKEY:2:${b64(rnd(32))}:-:mehr]"))
        assertTrue(de.devteck.aeroxchat.util.ReplyText.isUnknownControl(k.text()))
    }

    @Test fun key_dueOncePerDay_andSurvivesStorage() {
        val day = 24 * 60 * 60_000L
        val k = CallKey.create(rnd(32)).copy(sentAt = 10 * day)
        assertFalse(k.isDue(10 * day + 1000)); assertTrue(k.isDue(11 * day)); assertTrue(k.isDue(day))
        assertFalse(k.copy(acked = true).isDue(20 * day))
        assertTrue(k.copy(peer = b64(rnd(32))).isDue(10 * day + 11 * 60_000L)); assertFalse(k.copy(peer = b64(rnd(32))).isDue(10 * day + 60_000L))
        val full = k.copy(peer = b64(rnd(32)), acked = true)
        assertEquals(full, CallKey.fromJson(org.json.JSONObject(full.toJson().toString())))
        assertNull(CallKey.fromJson(null)); assertNull(CallKey.fromJson(org.json.JSONObject()))
    }

    // ---- Klingeln --------------------------------------------------------------------------------------------

    private fun offer(key: String = CallCrypto.encode(CallCrypto.newKeyPair().public)) =
        CallSignal(CallSignal.Type.OFFER, b64(rnd(16)), 1_800_000_000_000L, key, "a".repeat(56))

    @Test fun signal_roundTrip_andBoundToSenderRecipientAndMessage() {
        val o = offer()
        val t = CallSignal.seal(o, root, a, b, "m1")
        assertEquals(o, CallSignal.open(t, root, a, b, "m1"))
        assertNull(CallSignal.open(t, root, b, a, "m1"))
        assertNull(CallSignal.open(t, root, a, "AER-CCCC-0000-0003", "m1"))
        assertNull(CallSignal.open(t, root, a, b, "m2"))
        assertNull(CallSignal.open(t, rnd(32), a, b, "m1"))
        assertNull(CallSignal.open(t.dropLast(5) + "AAAA=", root, a, b, "m1"))
        assertNull(CallSignal.open("hallo", root, a, b, "m1"))
        val c = CallSignal(CallSignal.Type.CANCEL, o.callId, 5L)
        assertEquals(c, CallSignal.open(CallSignal.seal(c, root, b, a, "x"), root, b, a, "x"))
    }

    @Test fun signal_onlyValidOnionAddress() {
        listOf("example.com", "a".repeat(55), "A".repeat(56), "a".repeat(56) + ".evil").forEach {
            assertNull(CallSignal.open(CallSignal.seal(offer().copy(onion = it), root, a, b, "m"), root, a, b, "m"))
        }
    }

    private fun relayOffer(o: CallSignal = offer()) = o.copy(onion = "", relay = b64(rnd(32)))

    @Test fun signal_overTheServer_exactlyOneWay() {
        val o = relayOffer()
        assertEquals(o, CallSignal.open(CallSignal.seal(o, root, a, b, "m"), root, a, b, "m"))
        listOf(o.copy(relay = ""), o.copy(relay = b64(rnd(31))), o.copy(relay = "???")).forEach {
            assertNull(CallSignal.open(CallSignal.seal(it, root, a, b, "m"), root, a, b, "m"))
        }
        // Beides zugleich schreibt die App nie. Eine ältere Version findet hier keine Tor-Adresse und übergeht das Angebot.
        assertEquals("", CallSignal.open(CallSignal.seal(o.copy(onion = "a".repeat(56)), root, a, b, "m"), root, a, b, "m")!!.onion)
    }

    /** Das Tor-Angebot muss sich mit Version 2.12.0 vertragen. */
    @Test fun transcript_staysTheSameForTor_andCoversTheRoom() {
        val o = offer()
        assertEquals("AXC1|$a|$b|${o.callId}|${o.key}|${o.onion}", String(o.transcript(a, b)))
        val r = relayOffer(o)
        assertEquals("AXC1|$a|$b|${o.callId}|${o.key}||${r.relay}", String(r.transcript(a, b)))
    }

    /** Beide rufen gleichzeitig an, ein Klingeln kommt erst nach dem Gespräch an: Dafür darf es nicht mehr klingeln. */
    @Test fun lateRing_ofTheOtherCall_isDropped_butCallingBackRings() {
        val began = 1_000_000L
        assertTrue(CallSignal.isLeftover(a to began, a, began - 5_000))
        assertFalse("ruft nach dem Gespräch zurück", CallSignal.isLeftover(a to began, a, began + 3_000))
        assertFalse("ein anderer Kontakt", CallSignal.isLeftover(a to began, b, began - 5_000))
        assertFalse("seine Uhr geht falsch", CallSignal.isLeftover(a to began, a, began - 3_600_000))
        assertFalse(CallSignal.isLeftover(null, a, began))
    }

    // ---- Verschlüsselung -------------------------------------------------------------------------------------

    private class Pair2(val caller: CallCrypto.Caller, val callee: CallCrypto.Callee)

    private fun pair(rootB: ByteArray = root): Pair2 {
        val kp = CallCrypto.newKeyPair()
        val o = offer(CallCrypto.encode(kp.public))
        return Pair2(CallCrypto.Caller(root, o, kp.private, a, b), CallCrypto.Callee(rootB, o, a, b))
    }

    @Test fun handshake_andFramesInBothDirections() {
        val p = pair()
        val hello = p.callee.hello()
        val welcome = p.caller.accept(hello)!!
        assertEquals(CallCrypto.FRAME, hello.size); assertEquals(CallCrypto.FRAME, welcome.size)
        assertTrue(p.callee.verify(hello, welcome))
        val out = p.caller.session!!; val inn = p.callee.session
        val plain = CallPacket(CallPacket.State.ACTIVE, true, true, listOf(rnd(70), rnd(88))).encode()
        val f = out.seal(7, plain)
        assertEquals(CallCrypto.FRAME, f.size)
        assertArrayEquals(plain, inn.open(f))
        assertNull("eigenes Paket zurückgespielt", out.open(f))
        assertArrayEquals(plain, out.open(inn.seal(7, plain)))
        for (i in listOf(0, 3, 4, 150, 299)) assertNull(inn.open(f.copyOf().also { it[i] = (it[i] + 1).toByte() }))
    }

    @Test fun handshake_secondPathSharesSession_otherKeyIsRejected() {
        val p = pair()
        val w1 = p.callee.hello().let { it to p.caller.accept(it)!! }
        val s = p.caller.session
        val w2 = p.callee.hello().let { it to p.caller.accept(it)!! }
        assertTrue(p.callee.verify(w1.first, w1.second) && p.callee.verify(w2.first, w2.second))
        assertSame(s, p.caller.session)
        assertFalse("Antwort gehört zur Vorstellung", p.callee.verify(w1.first, w2.second))
    }

    @Test fun handshake_rejectsStrangersAndManipulation() {
        val p = pair(rootB = rnd(32))
        assertNull(p.caller.accept(p.callee.hello()))
        val q = pair()
        val h = q.callee.hello()
        for (i in listOf(0, 1, 20, 85, 97, 98, 129)) assertNull("Stelle $i", q.caller.accept(h.copyOf().also { it[i] = (it[i] + 1).toByte() }))
        assertNull(q.caller.accept(ByteArray(10)))
        assertNull("anderer Anruf", q.caller.accept(pair().callee.hello()))
        assertFalse(q.callee.verify(h, ByteArray(CallCrypto.FRAME)))
        assertNotNull(q.caller.accept(h))
    }

    @Test fun everyCallHasItsOwnKeys() {
        val p = pair(); val q = pair()
        p.caller.accept(p.callee.hello()); q.caller.accept(q.callee.hello())
        val plain = ByteArray(CallCrypto.PLAIN)
        assertFalse(p.caller.session!!.seal(0, plain).contentEquals(q.caller.session!!.seal(0, plain)))
        assertNull(q.callee.session.open(p.caller.session!!.seal(0, plain)))
    }

    @Test fun packet_alwaysSameSize() {
        for (audio in listOf(emptyList(), listOf(rnd(1)), listOf(rnd(90), rnd(90), rnd(90)), List(5) { rnd(60) }, listOf(rnd(91)))) {
            val e = CallPacket(CallPacket.State.ACTIVE, false, true, audio).encode()
            assertEquals(CallCrypto.PLAIN, e.size)
            val d = CallPacket.decode(e)!!
            val want = audio.filter { it.size <= CallPacket.MAX_AUDIO }.take(3)
            assertEquals(want.size, d.audio.size)
            want.zip(d.audio).forEach { (x, y) -> assertArrayEquals(x, y) }
        }
        assertNull(CallPacket.decode(ByteArray(CallCrypto.PLAIN) { 99 }))
        assertNull(CallPacket.decode(ByteArray(10)))
    }

    // ---- Ausgleich der Laufzeiten ----------------------------------------------------------------------------

    private fun packet() = CallPacket(CallPacket.State.ACTIVE, false, true, listOf(ByteArray(60)))

    /** Spielt [n] Pakete durch, [delay] ist die Laufzeit. Ergebnis: Zahl der Pausen je 20 ms, gespielte Pakete, letzter Vorlauf. */
    private fun play(n: Int, delay: (Int) -> Int?): Triple<Int, Int, Int> {
        val buf = PlayBuffer()
        val arrivals = (0 until n).mapNotNull { s -> delay(s)?.let { (s * 60 + it + 1_000_000).toLong() to s } }.sortedBy { it.first }
        var i = 0; var gaps = 0; var played = 0; var left = 0; var started = false; var high = -1
        var t = 1_000_000L
        val end = arrivals.last().first
        while (t < end) {
            while (i < arrivals.size && arrivals[i].first <= t) { buf.put(arrivals[i].second, packet(), t); high = maxOf(high, arrivals[i].second); i++ }
            if (left == 0) buf.take(t, high)?.let { left = 3; played++; started = true }
            if (left > 0) left-- else if (started) gaps++
            t += 20
        }
        return Triple(gaps, played, buf.targetMs)
    }

    @Test fun buffer_steadyLine_noGaps_shortDelay() {
        val (gaps, played, target) = play(1000) { 300 }
        assertEquals(0, gaps); assertTrue("$played", played > 990); assertTrue("$target", target <= 130)
    }

    @Test fun buffer_jitter_fewGaps() {
        val r = java.util.Random(4)
        val (gaps, played, target) = play(3000) { 250 + r.nextInt(180) }
        assertTrue("Pausen $gaps", gaps < 30); assertTrue("$played", played > 2980); assertTrue("$target", target in 180..300)
    }

    @Test fun buffer_lostPacketIsSkipped() {
        val (_, played, _) = play(500) { if (it % 50 == 49) null else 200 }
        assertTrue("$played", played in 480..490)
    }

    @Test fun buffer_longStall_doesNotLeaveSecondsOfDelay() {
        val buf = PlayBuffer()
        for (s in 0 until 100) buf.put(s, packet(), s * 60L + 200)
        var t = 6_000L
        while (buf.take(t, 99) != null) Unit
        // 5 s nichts, dann alles auf einmal
        t = 100 * 60 + 5_000L
        for (s in 100 until 184) buf.put(s, packet(), t)
        assertNotNull(buf.take(t, 183))
        assertTrue("${buf.surplusMs(t)}", buf.surplusMs(t) < 1_300)
    }

    @Test fun buffer_singleStallAtStart_isForgottenQuickly_repeatedStallsAreNot() {
        // Stocken zwischen 1 s und 2,2 s: Alles dazwischen kommt auf einmal.
        fun stall(s: Int, from: Int, to: Int) = if (s * 60 in from until to) to - s * 60 + 200 else 200
        val once = PlayBuffer()
        val order = (0 until 100).sortedBy { it * 60 + stall(it, 1000, 2200) }
        order.forEach { once.put(it, packet(), it * 60L + stall(it, 1000, 2200)) }
        assertTrue("nach 6 s: ${once.targetMs}", once.targetMs <= 200)
        val (gaps, _, target) = play(1500) { s -> val p = s * 60 % 2000; if (p < 600) 800 - p else 200 }
        assertTrue("Vorlauf $target", target in 500..750); assertTrue("Pausen $gaps", gaps < 60)
    }

    @Test fun link_numbersKeepRunningWithoutPath() {
        val key = ByteArray(32) { 7 }
        val link = CallLink({ _, _ -> })
        repeat(250) { link.send(packet()) }
        val sent = java.io.PipedInputStream(4096)
        val out = java.io.PipedOutputStream(sent)
        val never = java.io.PipedInputStream(java.io.PipedOutputStream())
        val t = kotlin.concurrent.thread(isDaemon = true) { link.run(Wire(never, out) { never.close() }, CallSession(key, key, key)) }
        for (i in 0 until 400) if (link.count == 0) Thread.sleep(5)
        link.send(packet())
        val frame = ByteArray(CallCrypto.FRAME).also { java.io.DataInputStream(sent).readFully(it) }
        assertEquals(250, CallSession.seq(frame))
        link.close(); t.interrupt()
    }

    @Test fun buffer_afterLongOutage_playsOnWithoutLoss() {
        // 15 s Aussetzer: Die Nummern laufen weiter, danach geht fast nichts verloren.
        val b = PlayBuffer()
        val missing = 100 until 350
        var played = 0
        var now = 0L
        while (now < 600 * 60L + 2000) {
            if (now % 60 == 20L) { val s = ((now - 200) / 60).toInt(); if (now >= 200 && s in 0 until 600 && s !in missing) b.put(s, packet(), now) }
            if (now % 60 == 40L && b.take(now, Int.MAX_VALUE) != null) played++
            now += 20
        }
        assertTrue("gespielt $played von 350", played >= 335)
    }

    @Test fun buffer_reordersAndIgnoresLate() {
        val buf = PlayBuffer()
        fun p(n: Int) = CallPacket(CallPacket.State.ACTIVE, false, true, listOf(byteArrayOf(n.toByte())))
        buf.put(1, p(1), 1000); buf.put(0, p(0), 1000)
        val got = ArrayList<Int>()
        buf.put(2, p(2), 1001)
        var t = 1000L
        while (got.size < 3 && t < 3000) { buf.take(t, 2)?.let { got.add(it.audio[0][0].toInt()) }; t += 20 }
        assertEquals(listOf(0, 1, 2), got)
        buf.put(1, p(1), t)
        assertNull(buf.take(t, 2))
    }

    // ---- Wiedergabe und Hinweise -----------------------------------------------------------------------------

    @Test fun pcm_fadesAtGaps_andKeepsEverySample() {
        val p = CallAudio.Pcm()
        p.add(ShortArray(500) { 10_000 })
        val a = p.next(16_000); val b = p.next(16_000); val c = p.next(16_000)
        assertEquals(listOf(320, 320, 320), listOf(a, b, c).map { it.data.size })
        assertEquals("blendet ein", 0, a.data[0].toInt()); assertEquals(10_000, a.data[319].toInt())
        assertTrue(a.full); assertFalse(b.full)
        assertEquals(10_000, b.data[179].toInt()); assertTrue("blendet aus", b.data[200] in 1..9_999); assertEquals(0, b.data[319].toInt())
        assertTrue(c.data.all { it.toInt() == 0 }); assertFalse("Pause ist keine leise Stelle", c.quiet)
        p.add(ShortArray(320))
        assertTrue(p.next(16_000).quiet)
    }

    @Test fun callLog_texts() {
        assertEquals(listOf("0:00", "0:07", "12:30", "1:02:03"), listOf(-3L, 7L, 750L, 3723L).map { CallResult.duration(it) })
        assertTrue(CallResult.IN_MISSED.text(0L, 0).startsWith("Verpasster Anruf um ") && CallResult.OUT_ANSWERED.text(0L, 65).endsWith(" Uhr, 1:05"))
        assertEquals(4, CallResult.entries.count { it.outgoing })
    }

    // ---- Wege ------------------------------------------------------------------------------------------------

    private fun wire(s: Socket) = Wire(s.getInputStream(), s.getOutputStream()) { s.close() }

    private inner class Two(val got: ConcurrentLinkedQueue<Int> = ConcurrentLinkedQueue()) {
        val p = pair()
        val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        val back = ConcurrentLinkedQueue<Int>()
        val host = CallLink({ s, _ -> back.add(s) })
        val guest = CallLink({ s, _ -> got.add(s) })
        val sockets = ArrayList<Socket>()

        init {
            thread(isDaemon = true) {
                try {
                    while (true) { val w = wire(server.accept()); thread(isDaemon = true) { try { CallLink.welcome(w, p.caller)?.let { host.run(w, it) } ?: w.close() } catch (_: java.io.IOException) { w.close() } } }
                } catch (_: java.io.IOException) {}
            }
        }

        fun dial(): Socket {
            val s = Socket(server.inetAddress, server.localPort)
            sockets.add(s)
            val w = wire(s)
            assertTrue(CallLink.greet(w, p.callee))
            thread(isDaemon = true) { guest.run(w, p.callee.session) }
            return s
        }
        fun close() { host.close(); guest.close(); server.close() }
    }

    private fun until(ms: Long = 5000, ok: () -> Boolean) { val e = System.currentTimeMillis() + ms; while (!ok()) { assertTrue("Zeit abgelaufen", System.currentTimeMillis() < e); Thread.sleep(5) } }

    @Test fun link_twoPaths_everyPacketOnce_andSurvivesLosingOne() {
        val t = Two()
        t.dial(); t.dial()
        until { t.host.count == 2 && t.guest.count == 2 }
        repeat(50) { t.host.send(packet()); t.guest.send(packet()); Thread.sleep(2) }
        until { t.got.size == 50 && t.back.size == 50 }
        t.sockets[0].close()
        until { t.host.count == 1 && t.guest.count == 1 }
        repeat(50) { t.host.send(packet()); Thread.sleep(2) }
        until { t.got.size == 100 }
        assertEquals((0 until 100).toSet(), t.got.toSet())
        t.dial()
        until { t.host.count == 2 }
        repeat(10) { t.host.send(packet()) }
        until { t.got.size == 110 }
        t.close()
        until { t.host.count == 0 && t.guest.count == 0 }
    }

    /** Dasselbe Gespräch über Tor und über den Server: zwei Schlüssel, jedes Paket kommt genau einmal an. */
    @Test fun link_waysWithDifferentKeys() {
        val got = ConcurrentLinkedQueue<Int>(); val back = ConcurrentLinkedQueue<Int>()
        val host = CallLink({ s, _ -> back.add(s) }); val guest = CallLink({ s, _ -> got.add(s) })
        val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        repeat(2) {
            val p = pair()
            val g = wire(Socket(server.inetAddress, server.localPort)); val h = wire(server.accept())
            thread(isDaemon = true) { host.run(h, CallLink.welcome(h, p.caller)!!) }
            assertTrue(CallLink.greet(g, p.callee))
            thread(isDaemon = true) { guest.run(g, p.callee.session) }
        }
        until { host.count == 2 && guest.count == 2 }
        repeat(100) { host.send(packet()); guest.send(packet()); Thread.sleep(2) }
        until { got.size == 100 && back.size == 100 }
        assertEquals(2, host.count)
        host.close(); guest.close(); server.close()
    }

    @Test fun link_closesSparePathsAfterAWhile() {
        var clock = 1000L
        val p = pair(); p.caller.accept(p.callee.hello())
        val link = CallLink({ _, _ -> }, { clock })
        val outs = List(4) { java.io.PipedOutputStream() }
        outs.forEach { o -> thread(isDaemon = true) { link.run(Wire(java.io.PipedInputStream(o, 1000), java.io.ByteArrayOutputStream()) { o.close() }, p.callee.session) } }
        until { link.count == 4 }
        link.dropSlowest(keep = 2, spare = true); assertEquals("noch zu früh", 4, link.count)
        clock += 11_000
        link.dropSlowest(keep = 2); assertEquals("nur eine Seite", 4, link.count)
        repeat(5) { link.dropSlowest(keep = 2, spare = true) }
        assertEquals(2, link.count)
        link.close()
    }

    @Test fun link_strangerIsTurnedAway() {
        val t = Two()
        val s = Socket(t.server.inetAddress, t.server.localPort)
        s.getOutputStream().write(ByteArray(CallCrypto.FRAME) { 1 })
        assertEquals(-1, s.getInputStream().read())
        assertEquals(0, t.host.count)
        t.close()
    }

    @Test fun link_closesPathWithForeignFrame() {
        val t = Two()
        val s = t.dial()
        until { t.host.count == 1 }
        s.getOutputStream().write(ByteArray(CallCrypto.FRAME) { 2 })
        until { t.host.count == 0 }
        assertTrue(t.back.isEmpty())
        t.close()
    }

    @Test fun link_silentAndSlowPaths() {
        var clock = 1000L
        val p = pair(); p.caller.accept(p.callee.hello())
        val got = ArrayList<Int>()
        val link = CallLink({ s, _ -> synchronized(got) { got.add(s) } }, { clock })
        val outs = List(2) { java.io.PipedOutputStream() }
        val keep = List(2) { thread(isDaemon = true) { link.run(Wire(java.io.PipedInputStream(outs[it], 100_000), java.io.ByteArrayOutputStream()) { outs[it].close() }, p.callee.session) } }
        until { link.count == 2 }
        val frames = List(300) { p.caller.session!!.seal(it, packet().encode()) }
        for (i in 0 until 300) {
            clock = 1000L + i * 60
            outs[0].write(frames[i]); outs[0].flush()
            until { synchronized(got) { got.size } == i + 1 }
            if (i >= 20) { val n = link.passed(); outs[1].write(frames[i - 20]); outs[1].flush(); if (i > 20) until { link.passed() > n || link.passed() >= i - 20 } }
        }
        assertTrue(link.hasSlowPath())
        link.dropSlowest(keep = 2)
        assertEquals("ohne Ersatz bleibt er", 2, link.count)
        link.dropSlowest(keep = 1)
        assertEquals(1, link.count)
        clock += 3_000; link.prune(); assertEquals(1, link.count)
        clock += 4_000; link.prune(); assertEquals(0, link.count)
        assertEquals(2, keep.size)
    }
}
