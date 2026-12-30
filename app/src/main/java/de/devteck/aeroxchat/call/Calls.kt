package de.devteck.aeroxchat.call

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.system.Os
import android.system.OsConstants
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import de.devteck.aeroxchat.crypto.CryptoManager
import de.devteck.aeroxchat.crypto.E2ee
import de.devteck.aeroxchat.crypto.Passes
import de.devteck.aeroxchat.crypto.SafetyNumber
import de.devteck.aeroxchat.crypto.SealedEnvelope
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.network.SecureNetworkClient
import de.devteck.aeroxchat.network.SendError
import de.devteck.aeroxchat.network.SendFailedException
import de.devteck.aeroxchat.tor.Tor
import de.devteck.aeroxchat.tor.TorNode
import de.devteck.aeroxchat.tor.TorWay
import de.devteck.aeroxchat.tor.connectOnion
import de.devteck.aeroxchat.tor.shut
import de.devteck.aeroxchat.util.LocalStorageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Anrufe von Handy zu Handy.
 *
 * Der Server überbringt nur das Klingeln, als verborgene Nachricht wie jede andere. Das Gespräch läuft über das Tor-Netz direkt
 * zum Handy des anderen: Der Anrufer ist für diesen einen Anruf unter einer neuen Tor-Adresse erreichbar, der Angerufene
 * verbindet sich dorthin. Keiner sieht die IP-Adresse des anderen. Ein Ausweichen auf einen direkten Weg gibt es nicht.
 *
 * Es läuft höchstens ein Anruf zugleich. Zustände ändern sich nur auf dem Hauptthread.
 */
object Calls {
    enum class Phase { PREPARING, CALLING, RINGING, INCOMING, CONNECTING, ACTIVE, RECONNECTING, ENDED }

    data class Ui(
        val callId: String,
        val contactId: String,
        val name: String,
        val avatarPath: String?,
        /** Schlüssel des Kontakts persönlich verglichen. */
        val checked: Boolean,
        val outgoing: Boolean,
        val phase: Phase,
        /** Beginn des Gesprächs, siehe [SystemClock.elapsedRealtime]. 0: noch nicht angenommen. */
        val since: Long = 0L,
        val muted: Boolean = false,
        val peerMuted: Boolean = false,
        val held: Boolean = false,
        val route: CallRoute = CallRoute.EARPIECE,
        val routes: List<CallRoute> = emptyList(),
        /** Grund am Ende. */
        val note: String = ""
    )

    private const val TAG = "Calls"
    private const val RING_MS = 60_000L
    private const val ANSWER_MS = 75_000L
    private const val PREPARE_MS = 60_000L
    private const val FRESH_MS = 60_000L
    private const val STALE_MS = 10 * 60_000L
    private const val SILENT_TRY_MS = 25_000L
    private const val GAP_MS = 1_500L
    private const val STUCK_MS = 15_000L
    private const val BRIDGE_STUCK_MS = 70_000L
    private const val LOST_MS = 60_000L
    private const val TRY_GAP_MS = 6_000L
    private const val RENEW_MS = 20_000L
    private const val MAX_TRIES = 6
    private const val GOODBYE_MS = 700L
    private const val SHOW_END_MS = 2_500L
    private const val HANDSHAKE_MS = 15_000

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client by lazy { SecureNetworkClient("https://trivor.devteck.de/api/v1") }
    private val random = SecureRandom()

    private val _ui = MutableStateFlow<Ui?>(null)
    val ui: StateFlow<Ui?> = _ui

    @Volatile
    private var current: Call? = null

    /** Ein Anruf läuft, klingelt oder wird gerade aufgebaut. */
    val isBusy: Boolean get() = current != null

    /** Für Tests austauschbar. */
    internal var devices: (Context) -> CallDevices = ::RealDevices

    private fun myId(): String? = CryptoManager.getKeyPair()?.let { CryptoManager.generateTrivorId(it.public) }

    // ---- Bedienung (Hauptthread) ------------------------------------------------------------------------------

    /** Ruft einen Kontakt an. Rückgabe: warum es nicht geht, oder null. Die Mikrofon-Berechtigung ist schon erteilt. */
    fun start(context: Context, contactId: String): String? {
        current?.let {
            if (it.shown) return if (it.contact.trivorId.equals(contactId, ignoreCase = true)) null else "Es läuft schon ein Anruf"
            it.finish(CallResult.IN_MISSED, "") // Nur eine alte Mitteilung, die noch geprüft wurde.
        }
        val app = context.applicationContext
        val contact = LocalStorageManager.findContact(app, contactId)
        if (contact == null || !CallKeys.canCall(contact)) {
            CallKeys.retry(app, contactId)
            return CallKeys.problem(contact)
        }
        if (!Tor.hasNetwork()) return "Keine Internetverbindung"
        val me = myId() ?: return "Keine Identität"
        val callId = ByteArray(16).also { random.nextBytes(it) }
        val id = Base64.getEncoder().encodeToString(callId)
        CallLog.markSeen(app, id) // Ein spätes „Beendet“ dazu ist kein verpasster Anruf.
        val call = Call(app, contact, me, id, outgoing = true)
        current = call
        call.begin()
        return null
    }

    fun accept() { current?.accept() }

    /** Ablehnen oder auflegen, je nachdem. */
    fun hangUp() { current?.hangUp() }

    fun setMuted(on: Boolean) { current?.setMuted(on) }

    fun choose(route: CallRoute) { current?.routes?.choose(route) }

    /** Beim Löschen aller Daten: sofort still, ohne Abschied und ohne Eintrag. */
    fun abort(context: Context) {
        val call = current
        current = null
        call?.kill()
        CallNotifications.hideIncoming(context)
        try { context.stopService(Intent(context, CallService::class.java)) } catch (_: Exception) {}
        CallLog.forget()
        _ui.value = null
    }

    // ---- Mitteilungen über den Server --------------------------------------------------------------------------

    /**
     * true: Der Umschlag gehörte zu einem Anruf und ist erledigt. Das geht auch bei gesperrter App. Der Schlüssel des Kontakts
     * beweist, dass die Mitteilung wirklich von ihm ist.
     */
    fun take(context: Context, raw: EncryptedMessageEnvelope): Boolean {
        if (raw.encryptedPayloadBase64.length > 10_000 || !SealedEnvelope.isSealed(raw.encryptedPayloadBase64)) return false
        val env = Passes.unwrap(context, raw) ?: return false
        if (env.viaInvite || env.msgType != CallSignal.MSG_TYPE) return false
        val me = myId() ?: return true
        val contact = LocalStorageManager.findContact(context, env.senderId) ?: return true
        val key = contact.call?.takeIf { it.peer.isNotEmpty() } ?: return true
        if (contact.isPending || contact.removedByPeer) return true
        val signal = CallSignal.open(env.sealedHead.ifEmpty { env.encryptedPayloadBase64 }, key.root(me, contact.trivorId), contact.trivorId, me, env.messageId) ?: return true
        val app = context.applicationContext
        main.post { received(app, contact, me, signal) }
        return true
    }

    private fun received(app: Context, contact: Contact, me: String, s: CallSignal) {
        var now = current
        if (now != null && now.callId == s.callId && now.contact.trivorId == contact.trivorId) {
            when (s.type) {
                CallSignal.Type.CANCEL -> now.peerEnded(CallPacket.State.ENDED)
                CallSignal.Type.DECLINE -> if (now.outgoing) now.peerEnded(CallPacket.State.DECLINED)
                CallSignal.Type.BUSY -> if (now.outgoing) now.peerEnded(CallPacket.State.BUSY)
                CallSignal.Type.OFFER -> Unit
            }
            return
        }
        if (s.type == CallSignal.Type.DECLINE || s.type == CallSignal.Type.BUSY || !CallLog.markSeen(app, s.callId)) return
        val age = System.currentTimeMillis() - s.at
        // Der Anruf ist schon vorbei, das Klingeln kam nie an oder viel zu spät.
        if (s.type == CallSignal.Type.CANCEL || age > STALE_MS) return missed(app, contact, s)
        var acceptNow = false
        if (now?.shown == false) {
            now.finish(CallResult.IN_MISSED, "") // Nur eine alte Mitteilung, die noch geprüft wurde.
            now = null
        }
        if (now != null) {
            val sameTime = now.outgoing && !now.connected && now.contact.trivorId == contact.trivorId
            if (!sameTime) {
                // Besetzt. Der andere erfährt es, hier bleibt ein Hinweis.
                scope.launch { send(app, contact, me, CallSignal(CallSignal.Type.BUSY, s.callId, System.currentTimeMillis())) }
                return missed(app, contact, s)
            }
            // Beide rufen sich gleichzeitig an: Der Anruf mit der kleineren Nummer gilt, und beide wollten ihn schon.
            if (now.callId < s.callId) return
            now.giveWay()
            acceptNow = true
        }
        val call = Call(app, contact, me, s.callId, outgoing = false, offer = s)
        current = call
        call.begin(ring = kotlin.math.abs(age) < FRESH_MS || acceptNow)
        if (acceptNow) call.accept()
    }

    private fun missed(app: Context, contact: Contact, s: CallSignal) {
        // Eine falsch gehende Uhr beim anderen soll den Hinweis nicht in die Zukunft legen.
        scope.launch { CallLog.add(app, s.callId, contact.trivorId, CallResult.IN_MISSED, minOf(s.at, System.currentTimeMillis()), 0) }
        CallNotifications.showMissed(app, contact.name)
    }

    /** Verschickt eine Mitteilung, immer ohne lesbare Absenderangabe. false: ging nicht hinaus. */
    private suspend fun send(app: Context, to: Contact, me: String, s: CallSignal): Boolean {
        val contact = LocalStorageManager.findContact(app, to.trivorId) ?: return false
        val key = contact.call ?: return false
        if (Passes.route(contact) != Passes.Route.SEALED) {
            E2ee.requestKeys(app, client, me, contact.trivorId)
            return false
        }
        val id = java.util.UUID.randomUUID().toString()
        val payload = CallSignal.seal(s, key.root(me, contact.trivorId), me, contact.trivorId, id)
        val env = EncryptedMessageEnvelope(
            messageId = id, senderId = me, recipientId = contact.trivorId, encryptedPayloadBase64 = payload,
            ivBase64 = "", signatureBase64 = "", msgType = CallSignal.MSG_TYPE
        )
        val wrapped = Passes.wrap(contact, env, payload, CallSignal.filler())
        val result = client.sendMessage(wrapped)
        if ((result.exceptionOrNull() as? SendFailedException)?.error == SendError.PASS_REJECTED) {
            Passes.rejected(app, contact.trivorId, wrapped.pass)
            E2ee.requestKeys(app, client, me, contact.trivorId)
        }
        return result.isSuccess
    }

    // ---- Ein Anruf ---------------------------------------------------------------------------------------------

    private class Call(
        val app: Context, val contact: Contact, val me: String, val callId: String, val outgoing: Boolean, private val offer: CallSignal? = null
    ) {
        private val root = contact.call!!.root(me, contact.trivorId)
        private val startedAt = System.currentTimeMillis()
        private val link = CallLink(::onPacket, SystemClock::elapsedRealtime)
        private val audio = CallAudio(devices(app), link::passed) { main.post { finish(result(), "Mikrofon oder Ton nicht verfügbar") } }
        val routes = CallRoutes(app, { r, all -> show { it.copy(route = r, routes = all) } }) { held ->
            audio.held = held
            show { it.copy(held = held) }
        }
        private val wake = app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aeroxchat:anruf").apply { setReferenceCounted(false) }
        private var bound: LocalSocket? = null
        private var tone: ToneGenerator? = null

        /** Angezeigt oder klingelnd. Sonst wird nur still geprüft, ob der Anrufer noch wartet. */
        var shown = false
            private set
        @Volatile private var state = if (outgoing) CallPacket.State.CALLING else CallPacket.State.RINGING
        @Volatile private var finished = false
        @Volatile private var stopped = false
        @Volatile private var peerState: CallPacket.State? = null
        @Volatile private var peerMuted = false
        private var peerSeq = -1
        private var offered = false
        private var acceptedAt = 0L
        /** Seit wann sich beide hören. */
        private var talkSince = 0L
        @Volatile private var muted = false
        private val connectedOnce: Boolean get() = link.heardAt > 0L

        /** Das Gespräch wurde angenommen. */
        val connected: Boolean get() = state == CallPacket.State.ACTIVE

        private fun show(change: (Ui) -> Ui) {
            if (shown && (current === this || finished)) _ui.value?.takeIf { it.callId == callId }?.let { _ui.value = change(it) }
        }

        private fun reveal(phase: Phase) {
            shown = true
            val myKey = try { Base64.getEncoder().encodeToString(CryptoManager.getKeyPair()!!.public.encoded) } catch (_: Exception) { "" }
            _ui.value = Ui(callId, contact.trivorId, contact.name, contact.avatarPath, SafetyNumber.isChecked(me, myKey, contact), outgoing, phase)
        }

        fun begin(ring: Boolean = true) {
            wake.acquire(10 * 60_000L)
            Tor.beginCall(app)
            if (outgoing) {
                reveal(Phase.PREPARING)
                routes.start()
                if (!CallService.start(app)) return finish(null, "Anruf konnte nicht beginnen")
                thread(name = "anruf-aufbau", isDaemon = true) { host() }
                main.postDelayed({
                    // Über eine Bridge dauert der erste Aufbau länger.
                    if (offered || finished) Unit
                    else if (TorNode.stand(app).second != TorWay.DIRECT) main.postDelayed({ if (!offered) unreachable() }, PREPARE_MS)
                    else unreachable()
                }, PREPARE_MS)
            } else {
                if (ring) ring() else main.postDelayed({ if (!shown) finish(CallResult.IN_MISSED, "") }, SILENT_TRY_MS)
                thread(name = "anruf-waehlen", isDaemon = true) { dial() }
            }
            thread(name = "anruf-takt", isDaemon = true) { tick() }
        }

        private fun unreachable() = finish(null, if (Tor.hasNetwork()) "Tor ist nicht erreichbar" else "Keine Internetverbindung")

        private fun ring() {
            if (shown || finished) return
            reveal(Phase.INCOMING)
            CallNotifications.showIncoming(app, _ui.value!!)
            main.postDelayed({ if (state == CallPacket.State.RINGING) finish(CallResult.IN_MISSED, "") }, RING_MS)
        }

        // ---- Anrufer ----

        /** Macht dieses Handy unter einer neuen Tor-Adresse erreichbar und lässt es dann beim Kontakt klingeln. */
        private fun host() {
            try {
                // Ein kalt gestartetes Tor braucht mehr als einen Versuch.
                while (true) {
                    try { shut(Tor.open()); break } catch (e: IOException) { if (finished) return else Thread.sleep(500) }
                }
                val file = TorNode.callSocketFile(app)
                file.delete()
                val socket = LocalSocket().apply { bind(LocalSocketAddress(file.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM)) }
                bound = socket
                val listening = LocalServerSocket(socket.fileDescriptor)
                if (stopped) return unbind()
                val id = Base64.getUrlEncoder().withoutPadding().encodeToString(Base64.getDecoder().decode(callId))
                Tor.openCall(id)
                val address = waitForAddress(id) ?: return
                val pair = CallCrypto.newKeyPair()
                val offer = CallSignal(CallSignal.Type.OFFER, callId, System.currentTimeMillis(), CallCrypto.encode(pair.public), address)
                val caller = CallCrypto.Caller(root, offer, pair.private, me, contact.trivorId)
                thread(name = "anruf-annahme", isDaemon = true) { listen(listening, caller) }
                main.post { offered = true }
                scope.launch {
                    val ok = !finished && send(app, contact, me, offer)
                    main.post {
                        if (!ok && !connectedOnce) finish(null, "Gerade nicht erreichbar")
                        else if (!finished) {
                            if (_ui.value?.phase == Phase.PREPARING) show { it.copy(phase = Phase.CALLING) }
                            main.postDelayed({ if (!connected) finish(CallResult.OUT_UNANSWERED, "Keine Antwort") }, ANSWER_MS)
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Aufbau: $e")
                main.post { finish(null, "Tor ist nicht erreichbar") }
            }
        }

        /** Klingeln lohnt erst, wenn die Adresse im Tor-Netz hinterlegt ist. Sonst sucht der andere vergeblich. */
        private fun waitForAddress(id: String): String? {
            var enoughAt = 0L
            var stand: Pair<Int, TorWay>? = null
            var standAt = 0L
            while (!finished) {
                val (address, uploads) = TorNode.call(app, id) ?: ("" to 0)
                if (address == "-") throw IOException("keine Adresse")
                val now = SystemClock.elapsedRealtime()
                // Beim Laden des Verzeichnisses wartet Tor sonst bis zu fünf Minuten auf einen Knoten, der nicht mehr antwortet.
                val next = TorNode.stand(app)
                if (next != stand) { stand = next; standAt = now }
                val limit = if (next.second == TorWay.DIRECT) STUCK_MS else BRIDGE_STUCK_MS
                if (uploads == 0 && now - standAt > limit) { Tor.retryCall(id); standAt = SystemClock.elapsedRealtime() }
                if (uploads > 0 && enoughAt == 0L) enoughAt = now + 1_500
                if (uploads >= 4 || (enoughAt in 1..now)) return address
                Thread.sleep(50)
            }
            return null
        }

        private fun listen(server: LocalServerSocket, caller: CallCrypto.Caller) {
            while (!stopped) {
                val s = try { server.accept() } catch (_: IOException) { return }
                thread(name = "anruf-weg", isDaemon = true) {
                    val wire = wire(s)
                    try {
                        s.soTimeout = HANDSHAKE_MS * Tor.patience()
                        val session = CallLink.welcome(wire, caller)
                        s.soTimeout = 0
                        if (session != null) link.run(wire, session)
                    } catch (_: IOException) {
                    } finally {
                        wire.close()
                    }
                }
            }
        }

        // ---- Angerufener ----

        /** Hält zwei Wege zum Anrufer offen und ersetzt einen, der abbricht oder dauerhaft hinterherhinkt. */
        private fun dial() {
            val callee = try {
                CallCrypto.Callee(root, offer!!, contact.trivorId, me)
            } catch (_: Exception) {
                main.post { finish(CallResult.IN_MISSED, "") }
                return
            }
            val opening = AtomicInteger()
            val fails = AtomicInteger()
            var begun = 0L
            while (!finished) {
                val want = if (link.hasSlowPath()) 3 else 2
                val busy = opening.get()
                val now = SystemClock.elapsedRealtime()
                // Einzelne Versuche bleiben hängen, vor allem gleich nach einem Netzwechsel. Nicht erst deren Ablauf abwarten.
                val stuck = link.count == 0 && busy in want until MAX_TRIES && now - begun > TRY_GAP_MS * Tor.patience()
                if ((link.count + busy < want || stuck) && Tor.hasNetwork()) {
                    if (stuck) Tor.callNotFound()
                    begun = now
                    opening.incrementAndGet()
                    thread(name = "anruf-weg", isDaemon = true) {
                        try {
                            path(callee, opening, fails)
                        } catch (_: IOException) {
                            if (link.count == 0 && fails.incrementAndGet() >= 2) Tor.callNotFound()
                            Thread.sleep(minOf(300L * fails.get(), 2_000L))
                            opening.decrementAndGet()
                        }
                    }
                }
                Thread.sleep(250)
            }
        }

        private fun path(callee: CallCrypto.Callee, opening: AtomicInteger, fails: AtomicInteger) {
            // Jeder Weg nimmt andere Stationen, sonst stockten beide zugleich.
            val s = connectOnion(offer!!.onion + ".onion", TorNode.CALL_PORT, 25_000 * Tor.patience(), ByteArray(16).also { random.nextBytes(it) }) {
                if (finished) throw IOException("beendet")
            }
            val wire = wire(s)
            try {
                s.soTimeout = HANDSHAKE_MS * Tor.patience()
                if (!CallLink.greet(wire, callee)) throw IOException("nicht der Anrufer")
                s.soTimeout = 0
            } catch (e: IOException) {
                wire.close()
                throw e
            }
            fails.set(0)
            opening.decrementAndGet()
            link.run(wire, callee.session)
        }

        private fun wire(s: LocalSocket) = Wire(s.inputStream, s.outputStream) { shut(s) }

        // ---- Laufender Anruf ----

        /** Schickt alle 60 ms ein gleich großes Paket, egal ob jemand spricht, stumm ist oder es noch klingelt. */
        private fun tick() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            var due = System.nanoTime()
            var round = 0
            while (!stopped) {
                link.send(CallPacket(state, muted, audio.opus, if (state == CallPacket.State.ACTIVE) audio.next() else emptyList()))
                if (++round % 10 == 0) main.post { watch() }
                if (round % 1000 == 0) wake.acquire(10 * 60_000L)
                due += CallPacket.STEP_MS * 1_000_000L
                val wait = (due - System.nanoTime()) / 1_000_000
                if (wait > 0) Thread.sleep(wait) else if (wait < -500) due = System.nanoTime()
            }
        }

        private fun onPacket(seq: Int, p: CallPacket) {
            if (p.state == CallPacket.State.ACTIVE && state == CallPacket.State.ACTIVE) audio.put(seq, p)
            if (p.state != peerState || p.muted != peerMuted) main.post { peerSays(seq, p) }
        }

        private fun peerSays(seq: Int, p: CallPacket) {
            if (seq < peerSeq || finished) return
            peerSeq = seq
            peerState = p.state
            if (p.muted != peerMuted) {
                peerMuted = p.muted
                show { it.copy(peerMuted = p.muted) }
            }
            when (p.state) {
                CallPacket.State.ENDED, CallPacket.State.DECLINED, CallPacket.State.BUSY -> peerEnded(p.state)
                CallPacket.State.RINGING -> if (outgoing && state == CallPacket.State.CALLING) {
                    show { it.copy(phase = Phase.RINGING) }
                    ringback()
                }
                CallPacket.State.ACTIVE -> if (outgoing && state == CallPacket.State.CALLING) talk()
                CallPacket.State.CALLING -> if (!outgoing) ring()
            }
        }

        private fun ringback() {
            if (tone == null) tone = try { ToneGenerator(AudioManager.STREAM_VOICE_CALL, 60).apply { startTone(ToneGenerator.TONE_SUP_RINGTONE) } } catch (_: RuntimeException) { null }
        }

        private fun quiet() {
            tone?.release()
            tone = null
        }

        fun accept() {
            if (outgoing || finished || state != CallPacket.State.RINGING) return
            if (!shown) reveal(Phase.INCOMING)
            CallNotifications.hideIncoming(app)
            routes.start()
            if (!CallService.start(app)) return finish(null, "Mikrofon nicht verfügbar")
            talk()
        }

        private fun talk() {
            quiet()
            state = CallPacket.State.ACTIVE
            audio.start()
            acceptedAt = SystemClock.elapsedRealtime()
            show { it.copy(phase = Phase.CONNECTING) }
            watch()
        }

        private var renewedAt = 0L

        /** Etwa zweimal je Sekunde: steht die Verbindung noch? */
        private fun watch() {
            if (finished) return
            link.prune()
            link.dropSlowest(keep = 2, spare = !outgoing)
            if (state != CallPacket.State.ACTIVE) return
            val now = SystemClock.elapsedRealtime()
            val silentFor = now - maxOf(link.heardAt, acceptedAt)
            if (silentFor > LOST_MS) return finish(result(), if (talkSince > 0L) "Verbindung verloren" else "Keine Verbindung")
            if (outgoing && silentFor > RENEW_MS && now - renewedAt > RENEW_MS) {
                renewedAt = now
                Tor.renewCall()
            }
            // Der Angerufene redet erst, wenn auch der Anrufer umgeschaltet hat.
            val good = connectedOnce && silentFor < GAP_MS && peerState == CallPacket.State.ACTIVE
            if (good && talkSince == 0L) talkSince = now
            val phase = if (good) Phase.ACTIVE else if (talkSince > 0L) Phase.RECONNECTING else Phase.CONNECTING
            if (_ui.value?.phase != phase) {
                show { it.copy(phase = phase, since = talkSince) }
                CallService.refresh(app)
            }
        }

        fun setMuted(on: Boolean) {
            muted = on
            audio.silent = on
            show { it.copy(muted = on) }
        }

        // ---- Ende ----

        private fun result(): CallResult? = when {
            outgoing -> if (talkSince > 0L) CallResult.OUT_ANSWERED else if (offered) CallResult.OUT_UNANSWERED else null
            else -> if (connected) CallResult.IN_ANSWERED else CallResult.IN_DECLINED
        }

        fun hangUp() = finish(result(), if (outgoing || connected) "Anruf beendet" else "")

        fun peerEnded(how: CallPacket.State) {
            if (finished) return
            peerState = how
            when {
                connected -> finish(result(), "Anruf beendet", byPeer = true)
                !outgoing -> finish(CallResult.IN_MISSED, "", byPeer = true)
                how == CallPacket.State.BUSY -> finish(CallResult.OUT_BUSY, "Besetzt", byPeer = true)
                how == CallPacket.State.DECLINED -> finish(CallResult.OUT_DECLINED, "Abgelehnt", byPeer = true)
                else -> finish(CallResult.OUT_UNANSWERED, "Keine Antwort", byPeer = true)
            }
        }

        /** Der andere hat gleichzeitig angerufen, sein Anruf übernimmt. */
        fun giveWay() {
            finished = true
            kill()
        }

        fun finish(result: CallResult?, note: String, byPeer: Boolean = false) {
            if (finished) return
            finished = true
            val seconds = if (talkSince > 0L) (SystemClock.elapsedRealtime() - talkSince) / 1000 else 0L
            val wasActive = connected
            val linkAlive = link.count > 0 && SystemClock.elapsedRealtime() - link.heardAt < GAP_MS
            state = if (!outgoing && result == CallResult.IN_DECLINED) CallPacket.State.DECLINED else CallPacket.State.ENDED
            quiet()
            audio.stop()
            routes.stop()
            CallNotifications.hideIncoming(app)
            try { app.stopService(Intent(app, CallService::class.java)) } catch (_: Exception) {}
            if (result != null) scope.launch {
                CallLog.add(app, callId, contact.trivorId, result, startedAt, seconds)
                if (result == CallResult.IN_MISSED) CallNotifications.showMissed(app, contact.name)
            }
            if (shown) {
                show { it.copy(phase = Phase.ENDED, note = note) }
                main.postDelayed({ if (_ui.value?.callId == callId) _ui.value = null }, if (note.isEmpty()) 0 else SHOW_END_MS)
            }
            // In einem Gespräch erfährt es der andere über die Verbindung selbst. Vorher oder ohne sie zusätzlich über den Server.
            val tell = when {
                byPeer || result == CallResult.IN_MISSED -> null
                wasActive -> if (linkAlive) null else CallSignal.Type.CANCEL
                outgoing -> if (offered) CallSignal.Type.CANCEL else null
                else -> CallSignal.Type.DECLINE
            }
            main.postDelayed({
                close()
                if (current === this) current = null
                scope.launch {
                    if (tell != null) send(app, contact, me, CallSignal(tell, callId, System.currentTimeMillis()))
                    main.post { if (current == null) Tor.endCall() }
                }
            }, if (byPeer) 0 else GOODBYE_MS)
        }

        private fun close() {
            stopped = true
            link.close()
            unbind()
            try { if (wake.isHeld) wake.release() } catch (_: Exception) {}
        }

        private fun unbind() {
            val s = bound ?: return
            // close allein weckt den Thread nicht, der auf die nächste Verbindung wartet.
            try { Os.shutdown(s.fileDescriptor, OsConstants.SHUT_RDWR) } catch (_: Exception) {}
            try { s.close() } catch (_: IOException) {}
        }

        fun kill() {
            finished = true
            quiet()
            audio.stop()
            routes.stop()
            close()
        }
    }
}
