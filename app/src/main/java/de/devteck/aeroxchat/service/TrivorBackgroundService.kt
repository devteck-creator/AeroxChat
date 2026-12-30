@file:Suppress("DestructuringDeclarationWithTooManyEntries")

package de.devteck.aeroxchat.service

import de.devteck.aeroxchat.crypto.CryptoManager
import de.devteck.aeroxchat.crypto.DeliveryPass
import de.devteck.aeroxchat.crypto.Passes
import de.devteck.aeroxchat.crypto.Vault
import de.devteck.aeroxchat.util.Inbox
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.model.Contact
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.network.SecureNetworkClient
import de.devteck.aeroxchat.network.TrivorWebSocketClient
import de.devteck.aeroxchat.util.LocalStorageManager
import de.devteck.aeroxchat.util.NotStoredException
import de.devteck.aeroxchat.util.NotificationHelper
import de.devteck.aeroxchat.util.SpaceGuard
import kotlinx.coroutines.*
import org.json.JSONObject

class TrivorBackgroundService : Service() {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)
    private lateinit var networkClient: SecureNetworkClient
    private var webSocketClient: TrivorWebSocketClient? = null
    private var pollJob: Job? = null
    private var outboxJob: Job? = null
    private var announceJob: Job? = null
    /** Ausweise, Kontaktaufnahme, Nachrichten: getrennt, damit ein hängender Weg über Tor nicht alles andere aufhält. */
    private val sendJobs = arrayOfNulls<Job>(4)
    private val outboxNow = de.devteck.aeroxchat.util.Outbox.wake
    /** Verborgene Nachrichten, die vor der Annahme eintrafen, zu der sie gehören. */
    private val early = ArrayList<EncryptedMessageEnvelope>()
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var forceOutbox = false
    @Volatile
    private var reconnected = false
    @Volatile
    private var resendNow = false
    private val pollNow = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    private val fetched by lazy { de.devteck.aeroxchat.util.Fetched(applicationContext.filesDir) }
    private val largeRetry = de.devteck.aeroxchat.util.LargeRetry()
    /** Speicherplatz: allgemein, und getrennt für große Nachrichten, damit kleine weiter ankommen. */
    private val space by lazy { SpaceGuard(applicationContext.filesDir) }
    private val largeSpace by lazy { SpaceGuard(applicationContext.filesDir) }

    /** Nachrichten vom WebSocket, die gerade verarbeitet werden. */
    private val working = java.util.concurrent.atomic.AtomicInteger(0)

    // Remembers recently processed messages: the same message arrives via WebSocket AND polling.
    private val seenMessages = object : LinkedHashMap<String, Long>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > 500
    }

    /**
     * Returns the envelope (with a guaranteed message id) or null if it was already processed.
     * Without a server-provided id, identical content from the same sender within 5s counts as duplicate.
     */
    private fun deduplicate(env: EncryptedMessageEnvelope): EncryptedMessageEnvelope? {
        val now = System.currentTimeMillis()
        return if (env.messageId.isNotBlank()) {
            val key = "id:${env.senderId}:${env.messageId}"
            if (seenMessages.containsKey(key)) null else { seenMessages[key] = now; env }
        } else {
            val key = "fp:${env.senderId}:${env.msgType}:${env.encryptedPayloadBase64.hashCode()}:${env.encryptedPayloadBase64.length}"
            val last = seenMessages[key]
            if (last != null && now - last < 5000L) null
            else {
                seenMessages[key] = now
                env.copy(messageId = java.util.UUID.randomUUID().toString())
            }
        }
    }

    companion object {
        const val EXTRA_TRIVOR_ID = "extra_trivor_id"
        private const val POLL_CONNECTED_MS = 30_000L
        private const val POLL_OFFLINE_MS = 4_000L
        /** So lange nach dem Verbinden wird öfter abgeholt: Der Server trägt eine alte Verbindung erst spät aus. */
        private const val SETTLE_MS = 90_000L
        private const val TICK_MS = 3_000L
        /** So lange darf der Empfang über Tor ausfallen, bevor ein Hinweis erscheint. */
        private const val TOR_DOWN_MS = 3 * 60_000L
        /** So lange bleibt das Handy nach einer Nachricht wach, damit auch die Empfangsbestätigung hinausgeht. */
        private const val RECEIVE_MS = 30_000L

        @Volatile
        private var current: TrivorBackgroundService? = null

        /** Prüft die Verbindung des laufenden Dienstes. false: Er läuft nicht. */
        /** [renew]: Verbindung in jedem Fall neu aufbauen, zum Beispiel weil sie jetzt über Tor laufen soll. */
        fun check(renew: Boolean = false): Boolean = current?.checkConnection(renew) != null
    }

    private val wakeLock by lazy {
        getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "aeroxchat:empfang").apply { setReferenceCounted(false) }
    }
    private var awakeUntil = 0L

    /** Hält das Handy höchstens [ms] wach. Ein längeres Halten bleibt bestehen. */
    private fun stayAwake(ms: Long): Long = synchronized(wakeLock) {
        val until = android.os.SystemClock.elapsedRealtime() + ms
        if (until > awakeUntil) try {
            wakeLock.acquire(ms)
            awakeUntil = until
        } catch (_: Exception) {}
        awakeUntil
    }

    /** Gibt frei, sofern seit [until] niemand länger wach bleiben wollte. */
    private fun maySleep(until: Long) = synchronized(wakeLock) {
        if (awakeUntil == until) {
            awakeUntil = 0L
            try { if (wakeLock.isHeld) wakeLock.release() } catch (_: Exception) {}
        }
    }

    /** Schlafzeit des Handys, als die Verbindung entstand. */
    @Volatile
    private var asleepWhenConnected = 0L
    @Volatile
    private var polledAt = 0L

    /** Vom Alarm geweckt: abholen und eine Verbindung ersetzen, die im Schlaf abgerissen sein kann. */
    private fun checkConnection(renew: Boolean) {
        if ((getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).activeNetwork == null) return
        val checkMs = if (de.devteck.aeroxchat.tor.Receive.viaTor) 2 * Wake.CHECK_MS else Wake.CHECK_MS // Über Tor dauert der Aufbau länger.
        val until = stayAwake(checkMs)
        serviceScope.launch {
            val start = android.os.SystemClock.elapsedRealtime()
            val ws = webSocketClient
            val stale = renew || Wake.isStale(Wake.asleepMs(), asleepWhenConnected)
            if (stale) networkClient.networkBack() // Auch das Abholen soll nicht an einer toten Verbindung hängen.
            if (ws != null) {
                if (!ws.isConnected) ws.reconnect() else if (stale) ws.renew()
            }
            pollNow.trySend(Unit)
            outboxNow.trySend(Unit)
            withTimeoutOrNull(checkMs) {
                do delay(300) while (polledAt < start || webSocketClient?.isConnected != true || working.get() > 0)
            }
            maySleep(until)
        }
    }

    override fun onCreate() {
        super.onCreate()
        current = this
        networkClient = SecureNetworkClient("https://trivor.devteck.de/api/v1")
        de.devteck.aeroxchat.util.AppSettings.load(applicationContext)
        de.devteck.aeroxchat.tor.Tor.start(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Hat Android die App im Hintergrund beendet, startet es den Dienst ohne Intent neu. Die ID ergibt sich dann aus dem Schlüssel.
        val trivorId = intent?.getStringExtra(EXTRA_TRIVOR_ID)
            ?: CryptoManager.getKeyPair()?.let { CryptoManager.generateTrivorId(it.public) }
            ?: run { stopSelf(); return START_NOT_STICKY }

        Wake.schedule(applicationContext)
        try {
            startForeground(1337, createForegroundNotification())
            NotificationHelper.hidePaused(applicationContext)
            stayAwake(Wake.CHECK_MS) // Vom Alarm oder nach dem Einschalten gestartet: erst verbinden, dann schlafen.
        } catch (e: IllegalStateException) {
            // Android erlaubt den Neustart im Hintergrund gerade nicht. Der Alarm versucht es wieder, sicher geht es beim Öffnen der App.
            android.util.Log.w("TrivorBackgroundService", "Nicht gestartet: ${e.javaClass.simpleName}")
            NotificationHelper.showPaused(applicationContext)
            stopSelf()
            return START_NOT_STICKY
        }

        // Start real-time WebSocket connection under wss://trivor.devteck.de/ws/{trivorId}
        if (webSocketClient == null) {
            webSocketClient = TrivorWebSocketClient(
                trivorId,
                onMessageReceived = { env ->
                    stayAwake(RECEIVE_MS)
                    working.incrementAndGet()
                    serviceScope.launch { try { receive(env) } finally { working.decrementAndGet() } }
                },
                onConnected = { renewed ->
                    asleepWhenConnected = Wake.asleepMs()
                    pollNow.trySend(Unit)
                    // Nach dem vorsorglichen Erneuern nichts vorziehen, sonst ginge alles Unbestätigte alle zehn Minuten hinaus.
                    if (!renewed) reconnected = true
                    forceOutbox = true // Jetzt geht das Netz sicher.
                    outboxNow.trySend(Unit)
                },
                // Sonst schläft das Handy ein, bevor die neue Verbindung steht.
                onLost = { stayAwake(Wake.CHECK_MS) },
                passMin = { Passes.minimum(applicationContext) },
                inviteMin = { de.devteck.aeroxchat.crypto.Invites.minimum(applicationContext) }
            ).apply { start() }
        }

        // Periodic polling fallback (only one loop, even if the service is started repeatedly)
        if (pollJob?.isActive == true) return START_STICKY
        pollJob = serviceScope.launch {
            var lastPoll = 0L
            while (isActive) {
                val now = System.currentTimeMillis()
                val connected = webSocketClient?.isConnected == true
                // Mit offenem WebSocket genügt ein seltener Abgleich, sonst kurze Abstände.
                val settled = connected && now - (webSocketClient?.connectedAt ?: 0L) !in 0 until SETTLE_MS
                val interval = if (settled) POLL_CONNECTED_MS else POLL_OFFLINE_MS
                // Nicht nebenher abholen: Der Server liefert dieselbe Nachricht auf beiden Wegen, große Medien lägen doppelt im Speicher.
                if (now - lastPoll >= interval && space.waits(android.os.SystemClock.elapsedRealtime())) {
                    lastPoll = now // Kein Platz: Was jetzt käme, ließe sich nicht speichern.
                    polledAt = android.os.SystemClock.elapsedRealtime()
                } else if (now - lastPoll >= interval && working.get() == 0) {
                    val before = lastPoll
                    lastPoll = now
                    try {
                        do {
                            var more = false
                            val stored = fetched.toConfirm()
                            networkClient.pollMessages(
                                trivorId, Passes.minimum(applicationContext), de.devteck.aeroxchat.crypto.Invites.minimum(applicationContext),
                                stored, smallOnly = android.os.SystemClock.elapsedRealtime().let { largeRetry.isPaused(it) || largeSpace.waits(it) }
                            ).onSuccess { envelopes ->
                                polledAt = android.os.SystemClock.elapsedRealtime()
                                fetched.confirmed(stored)
                                if (envelopes.isNotEmpty()) stayAwake(RECEIVE_MS)
                                val ws = webSocketClient
                                // Seit dem letzten Abholen verbunden und trotzdem kam etwas nur hier an: Der Server kennt die Verbindung nicht mehr.
                                val lost = settled && ws != null && ws.connectedAt < before && envelopes.any { it.messageId.isNotBlank() && !ws.wasPushed(it.messageId) }
                                val ok = envelopes.map { receive(it) }.all { it }
                                if (envelopes.any { it.encryptedPayloadBase64.length > SecureNetworkClient.LARGE_POLL }) largeRetry.succeeded()
                                if (lost) ws.reconnect()
                                // Sofort bestätigen, dabei kommt die nächste Portion.
                                more = ok && fetched.toConfirm().isNotEmpty()
                            }.onFailure { pollBroken(it) }
                        } while (more && isActive)
                    } catch (_: Exception) {}
                }
                watchTor()
                // Wartet höchstens 3 s, wird aber sofort geweckt, wenn der WebSocket sich verbindet.
                withTimeoutOrNull(TICK_MS) { pollNow.receive() }?.let { lastPoll = 0L }
            }
        }

        // Eigene Schleife für die Warteschlange, damit eine hängende Abfrage das Senden nicht blockiert.
        if (outboxJob?.isActive != true) {
            registerNetworkCallback()
            outboxJob = serviceScope.launch {
                var lastPurge = 0L
                while (isActive) {
                    // Tresor nach Ablauf sperren; offen: Briefkasten abarbeiten.
                    try {
                        Vault.lockIfDue(de.devteck.aeroxchat.security.AppLockState.relockAfterMs)
                        if (!Vault.isLocked(applicationContext.filesDir) && !Inbox.isEmpty(applicationContext.filesDir)) drainInbox()
                    } catch (_: Exception) {}
                    // Empfangsschlüssel wechseln und den neuen an alle Kontakte schicken (nur wenn fällig).
                    // Eigener Lauf, weil zwischen den Kontakten Pausen liegen.
                    if (announceJob?.isActive != true && !Vault.isLocked(applicationContext.filesDir)) announceJob = serviceScope.launch {
                        try { de.devteck.aeroxchat.crypto.E2ee.announceIfDue(applicationContext, networkClient, trivorId) } catch (_: Exception) {}
                    }
                    if (System.currentTimeMillis() - lastPurge >= 3_000L) {
                        lastPurge = System.currentTimeMillis()
                        try { LocalStorageManager.purgeExpiredMessages(applicationContext) } catch (_: Exception) {}
                    }
                    // Senden in einem eigenen Lauf: Über Tor kann es dauern, das Sperren des Tresors darf darauf nicht warten.
                    launchOnce(0) { Passes.distribute(applicationContext, networkClient, trivorId) }
                    launchOnce(1) { de.devteck.aeroxchat.util.Intros.tick(applicationContext, networkClient, trivorId) }
                    launchOnce(2) { sendDue() }
                    launchOnce(3) {
                        de.devteck.aeroxchat.call.CallLog.flush(applicationContext) // Hinweise von Anrufen bei gesperrter App
                        de.devteck.aeroxchat.call.CallKeys.distribute(applicationContext) { to, text -> sendSilent(trivorId, to, text) }
                    }
                    withTimeoutOrNull(TICK_MS) { outboxNow.receive() }
                }
            }
        }

        return START_STICKY
    }

    /** Verarbeitet eine Nachricht vom Server und merkt sie zum Bestätigen vor. false: hat nicht geklappt, er liefert sie noch einmal. */
    @Synchronized
    private fun receive(env: EncryptedMessageEnvelope): Boolean {
        if (!fetched.begin(env.ref)) return true
        val size = env.encryptedPayloadBase64.length
        val ok = try {
            if (!space.enough(size)) throw NotStoredException()
            processEnvelope(env)
        } catch (e: NotStoredException) {
            fetched.postponed(env.ref)
            noSpace(size)
            return false
        } catch (e: Exception) {
            android.util.Log.e("Empfang", "Nicht gespeichert: ${e.javaClass.simpleName}")
            false
        }
        if (ok) {
            fetched.finished(env.ref)
            val again = space.succeeded() or (size > SecureNetworkClient.LARGE_POLL && largeSpace.succeeded())
            if (again && !largeSpace.isShort) NotificationHelper.hideNoSpace(applicationContext)
            sayArrived(env)
        }
        return ok
    }

    /** Schon gemeldete Nachrichten: Jede nur einmal, sonst ließe sich mit Wiederholungen unbemerkt messen, wann das Handy antwortet. */
    private val saidArrived = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean = size > 500
    }

    /**
     * Meldet dem wartenden Absender sofort, dass die Nachricht auf diesem Handy liegt, auch bei gesperrter App. Über die eigene
     * angemeldete Verbindung: Dass sie hier angekommen ist, weiß der Server ohnehin. Von wem sie ist, erfährt er dabei nicht.
     */
    private fun sayArrived(raw: EncryptedMessageEnvelope) {
        if (!de.devteck.aeroxchat.crypto.SealedEnvelope.isSealed(raw.encryptedPayloadBase64)) return
        serviceScope.launch {
            try {
                val env = Passes.unwrap(applicationContext, raw) ?: return@launch
                if (env.viaInvite || env.arrival.isEmpty()) return@launch
                val contact = LocalStorageManager.findContact(applicationContext, env.senderId)?.takeIf { !it.isPending && !it.removedByPeer } ?: return@launch
                val root = contact.call?.takeIf { it.peer.isNotEmpty() }?.root(env.recipientId, contact.trivorId) ?: return@launch
                val proof = de.devteck.aeroxchat.crypto.ArrivalProof
                if (!proof.same(proof.ask(root, env.messageId), env.arrival)) return@launch
                // Offen: nur, was wirklich im Chat steht. Gesperrt liegt sie im Briefkasten.
                val dir = applicationContext.filesDir
                if (!Vault.isLocked(dir) && !de.devteck.aeroxchat.util.Received.has(dir, env.senderId, env.messageId)) return@launch
                if (synchronized(saidArrived) { saidArrived.put("${contact.trivorId}:${env.messageId}", Unit) } != null) return@launch
                delay((100L..500L).random()) // Die genaue Antwortzeit verriete, ob das Handy gerade benutzt wird.
                webSocketClient?.sendText(org.json.JSONObject().put("got", org.json.JSONArray().put(raw.messageId).put(proof.proof(root, env.messageId))).toString())
            } catch (_: Exception) {}
        }
    }

    private fun noSpace(size: Int) {
        android.util.Log.w("Empfang", "Zu wenig Speicherplatz")
        // Passt nur diese große nicht, kommen kleine weiter an.
        (if (size > SecureNetworkClient.LARGE_POLL && space.enough(0)) largeSpace else space).failed(android.os.SystemClock.elapsedRealtime())
        NotificationHelper.showNoSpace(applicationContext)
    }

    private fun pollBroken(e: Throwable) {
        if (e !is de.devteck.aeroxchat.network.PollBrokenException) return
        if (e.large || e.outOfMemory) largeRetry.failed(android.os.SystemClock.elapsedRealtime())
        // Passt nie in den Speicher: nach einigen Versuchen aufgeben, der Kontakt sendet sie viel später noch einmal.
        if (e.outOfMemory) e.refs.forEach { fetched.begin(it) }
    }

    /** Seit wann der Empfang über Tor trotz Netz nicht klappt, 0 = er klappt. Zählt nur, solange das Handy wach ist. */
    private var torDownSince = 0L
    private var torDownShown = false

    /** Es gibt kein Ausweichen auf den direkten Weg. Klappt Tor länger nicht, muss der Nutzer das erfahren. */
    private fun watchTor() {
        val now = android.os.SystemClock.uptimeMillis()
        val down = de.devteck.aeroxchat.tor.Receive.viaTor && webSocketClient?.isConnected != true && de.devteck.aeroxchat.tor.Tor.hasNetwork()
        if (!down) torDownSince = 0L else if (torDownSince == 0L) torDownSince = now
        val show = down && now - torDownSince >= TOR_DOWN_MS
        if (show == torDownShown) return
        torDownShown = show
        if (show) NotificationHelper.showNoTor(applicationContext) else NotificationHelper.hideNoTor(applicationContext)
    }

    @Volatile
    private var lastResend = 0L
    private var torMisses = 0

    /** Startet einen Sendelauf, wenn er nicht noch läuft. */
    private fun launchOnce(which: Int, block: suspend () -> Unit) {
        if (sendJobs[which]?.isActive == true) return
        sendJobs[which] = serviceScope.launch {
            try { if (which == 2 || !Vault.isLocked(applicationContext.filesDir)) block() } catch (_: Exception) {}
        }
    }

    /** Warteschlange und unbestätigte Nachrichten. Läuft nie doppelt. */
    private suspend fun sendDue() {
        try {
            if (de.devteck.aeroxchat.util.Outbox.hasPending(applicationContext)) {
                val force = de.devteck.aeroxchat.util.Outbox.takeForced() || forceOutbox
                forceOutbox = false
                val left = de.devteck.aeroxchat.util.Outbox.flush(applicationContext, networkClient, force)
                android.util.Log.d("Outbox", "Warteschlange: $left offen")
            }
        } catch (e: Exception) {
            android.util.Log.e("Outbox", "Flush fehlgeschlagen: ${e.javaClass.simpleName}")
        }
        // Unbestätigte Nachrichten erneut senden (nach Zeitplan, nach dem Wiederverbinden vorgezogen).
        if (reconnected) {
            reconnected = false
            lastResend = 0L
            try { de.devteck.aeroxchat.util.Unacked.expedite(applicationContext.filesDir) } catch (_: Exception) {}
        }
        try { de.devteck.aeroxchat.util.Outbox.resumeInterrupted(applicationContext) } catch (_: Exception) {}
        if (resendNow || System.currentTimeMillis() - lastResend >= 60_000L) {
            resendNow = false
            lastResend = System.currentTimeMillis()
            val noTor = try { de.devteck.aeroxchat.util.Outbox.resendUnacked(applicationContext, networkClient) } catch (_: Exception) { false }
            // Tor startet vielleicht gerade erst: ein paar Mal bald wieder versuchen, dann im normalen Takt.
            torMisses = if (noTor) torMisses + 1 else 0
            if (torMisses in 1..6) lastResend = System.currentTimeMillis() - 50_000L
        }
    }

    /** Sobald wieder Netz da ist: sofort abholen und die Warteschlange senden. */
    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        try {
            val cm = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                private val state = de.devteck.aeroxchat.tor.NetworkState(cm.activeNetwork != null)
                override fun onAvailable(network: android.net.Network) = back(state.available(network))
                override fun onBlockedStatusChanged(network: android.net.Network, blocked: Boolean) {
                    if (state.blocked(blocked)) back(true)
                }
                override fun onLost(network: android.net.Network) = state.lost()

                private fun back(changed: Boolean) {
                    if (changed) {
                        networkClient.networkBack()
                        largeRetry.networkBack()
                        de.devteck.aeroxchat.tor.Tor.networkBack()
                        de.devteck.aeroxchat.util.Intros.networkBack()
                        webSocketClient?.reconnect()
                    }
                    pollNow.trySend(Unit)
                    forceOutbox = true
                    outboxNow.trySend(Unit)
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        } catch (_: Exception) {}
    }

    /** true: gespeichert oder bewusst verworfen. */
    @Synchronized
    private fun processEnvelope(rawEnv: EncryptedMessageEnvelope): Boolean {
        // Ein Anruf wartet nicht, bis jemand die App entsperrt.
        if (de.devteck.aeroxchat.call.Calls.take(applicationContext, rawEnv)) return true
        synchronized(Vault.gate) {
            val dir = applicationContext.filesDir
            // Gesperrt, oder noch Älteres im Briefkasten: hinten anstellen, damit die Reihenfolge bleibt.
            if (Vault.isLocked(dir) || !Inbox.isEmpty(dir)) {
                try { Inbox.put(dir, rawEnv) } catch (e: java.io.IOException) { throw NotStoredException(e) }
                if (Vault.isLocked(dir)) notifyWhileLocked(rawEnv)
                return true
            }
            return handleEnvelope(rawEnv)
        }
    }

    /** Gesperrt ist der Inhalt nicht lesbar, nur der Absender steht auf dem Umschlag. */
    private fun notifyWhileLocked(rawEnv: EncryptedMessageEnvelope) {
        val env = Passes.unwrap(applicationContext, rawEnv) ?: return
        if (env.viaInvite) {
            de.devteck.aeroxchat.util.Intros.noticeWhileLocked(applicationContext, env)?.let { NotificationHelper.showSecureNotification(applicationContext, it) }
            return
        }
        if (env.msgType == de.devteck.aeroxchat.util.Delivery.MSG_TYPE) return // nur eine Empfangsbestätigung
        val kind = de.devteck.aeroxchat.crypto.E2ee.kindOfPlainPayload(env.encryptedPayloadBase64)
        if (kind == de.devteck.aeroxchat.crypto.E2ee.Kind.KEYS || kind == de.devteck.aeroxchat.crypto.E2ee.Kind.KEYREQ) return
        val contact = LocalStorageManager.getContacts(applicationContext)
            .find { it.trivorId.trim().equals(env.senderId.trim(), ignoreCase = true) }
        if (env.anonymous && contact == null) return
        if (!env.anonymous && !de.devteck.aeroxchat.network.WireId.isFrom(contact, env.longId)) return
        // Unbekannte Absender melden sich nur mit einer Anfrage, alles andere wird später verworfen.
        if (contact == null && kind != de.devteck.aeroxchat.crypto.E2ee.Kind.REQUEST) return
        NotificationHelper.showSecureNotification(applicationContext, contact?.name ?: "Neue Kontaktanfrage")
    }

    /** Nach dem Entsperren: den Briefkasten in der Reihenfolge des Eintreffens abarbeiten. */
    @Synchronized
    private fun drainInbox() {
        synchronized(Vault.gate) {
            val dir = applicationContext.filesDir
            if (Vault.isLocked(dir) || space.waits(android.os.SystemClock.elapsedRealtime())) return
            try {
                Inbox.drain(dir) { env ->
                    handleEnvelope(env)
                    true
                }
            } catch (_: NotStoredException) {
                noSpace(0) // Der Umschlag bleibt im Briefkasten.
                return
            }
            if (space.succeeded() && !largeSpace.isShort) NotificationHelper.hideNoSpace(applicationContext)
        }
    }

    /** Bestätigt dem Absender, dass seine Nachricht gespeichert ist (verschlüsselt). */
    private fun sendReceipt(myId: String, to: String, messageId: String) =
        // Etwas später: Käme sie sofort, ließe der Zeitpunkt auf den Absender der Nachricht schließen.
        sendSilent(myId, to, de.devteck.aeroxchat.util.Delivery.receiptText(messageId), delayMs = (2_000L..15_000L).random())

    /** Verschlüsselte Mitteilung von App zu App, für die der Empfänger keine Benachrichtigung bekommt. */
    private fun sendSilent(myId: String, to: String, text: String, delayMs: Long = 0L) {
        val b64 = java.util.Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
        serviceScope.launch {
            delay(delayMs)
            // Inzwischen entfernt: Ohne seinen Ausweis ginge die Mitteilung offen hinaus, und er braucht sie nicht mehr.
            val still = LocalStorageManager.getContacts(applicationContext).firstOrNull { it.trivorId.trim().equals(to.trim(), ignoreCase = true) }
            if (still == null || still.removedByPeer) return@launch
            de.devteck.aeroxchat.util.Outbox.send(
                applicationContext, networkClient,
                EncryptedMessageEnvelope(
                    messageId = java.util.UUID.randomUUID().toString(),
                    senderId = myId,
                    recipientId = to,
                    encryptedPayloadBase64 = b64,
                    ivBase64 = "MOCK_IV",
                    signatureBase64 = "MOCK_SIGNATURE",
                    msgType = de.devteck.aeroxchat.util.Delivery.MSG_TYPE
                )
            )
        }
    }

    /** true: gespeichert oder bewusst verworfen. */
    private fun handleEnvelope(received: EncryptedMessageEnvelope): Boolean {
        val rawEnv = Passes.unwrap(applicationContext, received) ?: return true
        if (rawEnv.viaInvite) {
            handleIntro(rawEnv)
            return true
        }
        // Von jemandem, den wir selbst angefragt haben: Seine Annahme kommt gleich, erst danach ist das hier lesbar.
        if (rawEnv.anonymous && waitsForAccept(rawEnv)) {
            if (early.size < 20 && early.none { it.messageId == rawEnv.messageId }) early.add(rawEnv)
            return true
        }
        return try {
            openAndApply(rawEnv)
            true
        } catch (_: OutOfMemoryError) {
            // Nicht abstürzen. Sie kommt noch einmal und darf dann nicht als doppelt gelten.
            seenMessages.remove("id:${rawEnv.senderId}:${rawEnv.messageId}")
            android.util.Log.e("Empfang", "Speicher zu knapp, Nachricht wird erneut erwartet")
            false
        } catch (e: Exception) {
            seenMessages.remove("id:${rawEnv.senderId}:${rawEnv.messageId}")
            throw e
        }
    }

    private fun waitsForAccept(env: EncryptedMessageEnvelope): Boolean = env.encryptedPayloadBase64.length < 200_000 &&
        LocalStorageManager.getContacts(applicationContext).any { it.isPending && (it.intro?.myRef ?: 0L) > 0L && it.trivorId.equals(env.senderId.trim(), ignoreCase = true) }

    /** Anfrage, Annahme, Ablehnung oder Abbruch ohne lesbare Absenderangabe. */
    private fun handleIntro(env: EncryptedMessageEnvelope) {
        val r = de.devteck.aeroxchat.util.Intros.incoming(applicationContext, networkClient, env) { block ->
            serviceScope.launch { try { block() } catch (_: Exception) {} }
        }
        r.message?.let { openAndApply(it) }
        if (r.activated) {
            val now = early.filter { it.senderId.equals(env.senderId, ignoreCase = true) }
            early.removeAll(now)
            now.forEach { try { handleEnvelope(it) } catch (_: Exception) {} }
        }
        if (r.passAgain) Passes.resend(applicationContext, env.senderId)
        r.notify?.let { NotificationHelper.showSecureNotification(applicationContext, it) }
        if (r.activated) serviceScope.launch { de.devteck.aeroxchat.util.Handshake.sendProfile(applicationContext, networkClient, env.recipientId, env.senderId) }
        if (r.sendNow) {
            forceOutbox = true
            outboxNow.trySend(Unit)
        }
    }

    private fun openAndApply(rawEnv: EncryptedMessageEnvelope) {
        if (!rawEnv.anonymous && !checkSender(rawEnv)) return
        // Schon gespeichert und erneut gesendet: nur die Bestätigung wiederholen.
        when (de.devteck.aeroxchat.util.Received.check(applicationContext.filesDir, rawEnv.senderId, rawEnv.messageId)) {
            de.devteck.aeroxchat.util.Received.State.ACK_AGAIN -> {
                sendReceipt(rawEnv.recipientId, rawEnv.senderId, rawEnv.messageId)
                return
            }
            de.devteck.aeroxchat.util.Received.State.IGNORE -> return
            de.devteck.aeroxchat.util.Received.State.NEW -> Unit
        }
        val deduped = deduplicate(rawEnv) ?: return
        val knownContact = LocalStorageManager.getContacts(applicationContext)
            .find { it.trivorId.trim().equals(deduped.senderId.trim(), ignoreCase = true) }
        val opened = de.devteck.aeroxchat.crypto.E2ee.openIncoming(
            applicationContext, deduped, knownContact,
            onNeedKeys = { serviceScope.launch {
                de.devteck.aeroxchat.crypto.E2ee.requestKeys(applicationContext, networkClient, deduped.recipientId, deduped.senderId)
                // Kann der Absender uns nicht mehr erreichen (alter Schlüssel gelöscht), bekommt er den aktuellen.
                if (knownContact != null && !knownContact.isPending) de.devteck.aeroxchat.crypto.E2ee.offerKeys(applicationContext, networkClient, deduped.recipientId, deduped.senderId)
            } },
            onNeedBundle = { gap -> serviceScope.launch {
                de.devteck.aeroxchat.crypto.E2ee.sendBundle(applicationContext, networkClient, deduped.recipientId, deduped.senderId, gap)
            } },
            onKeysRequested = {
                // Vielleicht fehlt ihm auch der Zustellausweis.
                Passes.resend(applicationContext, deduped.senderId)
                serviceScope.launch { de.devteck.aeroxchat.crypto.E2ee.sendKeys(applicationContext, networkClient, deduped.recipientId, deduped.senderId) }
            }
        )
        when (opened) {
            is de.devteck.aeroxchat.crypto.E2ee.Incoming.Ok -> {
                applyMessage(rawEnv, deduped, knownContact, opened.env)
                // Erst jetzt den benutzten Schlüssel löschen. Schlägt das fehl, bleibt nur der alte Stand stehen.
                try { opened.commit() } catch (e: Exception) { android.util.Log.e("E2ee", "Schlüsselstand nicht gespeichert: ${e.javaClass.simpleName}") }
            }
            is de.devteck.aeroxchat.crypto.E2ee.Incoming.Handled -> {
                // Schlüssel eingetroffen: wartende Nachrichten sofort senden.
                forceOutbox = true
                outboxNow.trySend(Unit)
            }
            is de.devteck.aeroxchat.crypto.E2ee.Incoming.Drop -> {
                // Ein neu verpacktes Exemplar mit derselben Nummer darf nicht als doppelt gelten.
                if (opened.retry) seenMessages.remove("id:${deduped.senderId}:${deduped.messageId}")
                if (opened.notice != null && knownContact != null) de.devteck.aeroxchat.crypto.E2ee.notice(applicationContext, knownContact.trivorId, opened.notice)
            }
        }
    }

    /** Offene Nachricht: Der Server nennt den geprüften Absender lang. false: ein anderer mit derselben kurzen ID. */
    private fun checkSender(env: EncryptedMessageEnvelope): Boolean {
        if (env.longId.isBlank()) return true
        val contact = LocalStorageManager.getContacts(applicationContext).find { it.trivorId.trim().equals(env.senderId.trim(), ignoreCase = true) } ?: return true
        if (!de.devteck.aeroxchat.network.WireId.isFrom(contact, env.longId)) return false
        if (de.devteck.aeroxchat.network.WireId.isUnknown(contact)) {
            // Bisher war nur seine kurze ID bekannt. Ab jetzt kann ihm die App antworten und nimmt nur noch diesen Schlüssel an.
            LocalStorageManager.updateContact(applicationContext, contact.trivorId) { it.copy(fullId = env.longId) }
            de.devteck.aeroxchat.crypto.E2ee.requestAnswered(contact.trivorId)
        }
        return true
    }

    /** Verarbeitet eine entschlüsselte Nachricht. */
    private fun applyMessage(rawEnv: EncryptedMessageEnvelope, deduped: EncryptedMessageEnvelope, knownContact: Contact?, env: EncryptedMessageEnvelope) {
        val sessionStart = LocalStorageManager.getSessionStartTime(applicationContext)
        // Der Zeitstempel stammt vom Absender (dessen Uhr kann falsch gehen). Deshalb großzügige
        // Toleranz von 24 Stunden, damit Nachrichten nicht still verloren gehen.
        if (sessionStart > 0L && env.timestamp < (sessionStart - 24 * 60 * 60 * 1000L)) {
            return
        }

        val wire = de.devteck.aeroxchat.util.ViewOnce.parseWire(env.msgType)
        val detectedMsgType = LocalStorageManager.receivedType(wire.base, env.encryptedPayloadBase64)

        val decodedText = when (detectedMsgType) {
            "image" -> "Bild"
            "video" -> "Video"
            "file" -> "Datei"
            "audio" -> "Sprachnachricht"
            // Nur bei Text: Ein Video als Text zu lesen, kostet viel Speicher und bringt nichts.
            else -> try {
                String(java.util.Base64.getDecoder().decode(env.encryptedPayloadBase64), Charsets.UTF_8)
            } catch (_: Exception) {
                env.encryptedPayloadBase64
            }
        }

        // Format aushandeln, bevor die Kontaktliste für die weitere Verarbeitung gelesen wird.
        if (knownContact != null && !knownContact.isPending) {
            val isCaps = decodedText.startsWith(de.devteck.aeroxchat.util.Caps.PREFIX)
            if (isCaps && !knownContact.readsV4 && de.devteck.aeroxchat.util.Caps.readsV4(decodedText)) {
                LocalStorageManager.setReadsV4(applicationContext, knownContact.trivorId)
            }
            // AX3 und AX4 sind unterschrieben: Nur damit darf ein Startpaket kommen.
            val olderFormat = de.devteck.aeroxchat.crypto.MessageCrypto.isRotating(deduped.encryptedPayloadBase64)
            if (decodedText.startsWith(de.devteck.aeroxchat.crypto.E2ee.BUNDLE)) {
                if (olderFormat && de.devteck.aeroxchat.crypto.E2ee.acceptBundle(applicationContext, knownContact, decodedText)) {
                    // Erste Nachricht im neuen Format: Damit hat auch der Kontakt sofort eine Sitzung.
                    sendSilent(deduped.recipientId, knownContact.trivorId, de.devteck.aeroxchat.util.Caps.text())
                    if (knownContact.ratchet) {
                        // Er hatte seinen Schlüsselstand verloren und Offenes nicht lesen können.
                        de.devteck.aeroxchat.util.Unacked.retryNow(applicationContext.filesDir, knownContact.trivorId)
                        resendNow = true
                    }
                    forceOutbox = true
                    outboxNow.trySend(Unit)
                }
                return
            }
            if (isCaps && de.devteck.aeroxchat.util.Caps.readsV5(decodedText)) {
                if (!knownContact.readsV5) LocalStorageManager.setReadsV5(applicationContext, knownContact.trivorId)
                if (!olderFormat) {
                    // Antwort auf unser Startpaket: Wartendes kann jetzt hinaus.
                    forceOutbox = true
                    outboxNow.trySend(Unit)
                } else if (!de.devteck.aeroxchat.crypto.E2ee.hasSession(applicationContext, knownContact)) serviceScope.launch {
                    de.devteck.aeroxchat.crypto.E2ee.sendBundle(
                        applicationContext, networkClient, deduped.recipientId, knownContact.trivorId, de.devteck.aeroxchat.crypto.E2ee.GAP_FIRST
                    )
                }
            }
            if (olderFormat && !knownContact.readsV5 &&
                de.devteck.aeroxchat.util.Caps.isDue(knownContact.capsSentAt, System.currentTimeMillis())
            ) {
                LocalStorageManager.setCapsSentAt(applicationContext, knownContact.trivorId, System.currentTimeMillis())
                sendSilent(deduped.recipientId, knownContact.trivorId, de.devteck.aeroxchat.util.Caps.text())
            }
            if (isCaps) return
            // Zustellausweise nur im Format AX5: Dort ist der Absender bewiesen und nichts erneut einspielbar.
            if (decodedText.startsWith(DeliveryPass.PREFIX)) {
                if (!olderFormat) DeliveryPass.parse(
                    decodedText, knownContact.trivorId, de.devteck.aeroxchat.crypto.MessageCrypto.publicKeyFromX509(knownContact.publicKeyBase64)
                )?.takeUnless {
                    // Verspätet eingetroffen und schon durch einen neueren ersetzt.
                    it.id < knownContact.passId && knownContact.passId <= System.currentTimeMillis()
                }?.let {
                    LocalStorageManager.setPeerPass(applicationContext, knownContact.trivorId, it)
                    // Sein erster Ausweis: Unseren hat er vielleicht noch mit einer älteren Version bekommen und verworfen.
                    if (!knownContact.sealedSender && knownContact.passSentId > 0L && knownContact.passAckedId == 0L) {
                        Passes.resend(applicationContext, knownContact.trivorId)
                    }
                    de.devteck.aeroxchat.crypto.E2ee.requestAnswered(knownContact.trivorId)
                    sendSilent(deduped.recipientId, knownContact.trivorId, DeliveryPass.okText(it.id))
                    forceOutbox = true
                    outboxNow.trySend(Unit)
                }
                return
            }
            // Anruf-Schlüssel ebenso nur im Format AX5.
            if (decodedText.startsWith(de.devteck.aeroxchat.call.CallKey.PREFIX)) {
                if (!olderFormat) de.devteck.aeroxchat.call.CallKeys.received(applicationContext, knownContact.trivorId, decodedText)
                    ?.let { sendSilent(deduped.recipientId, knownContact.trivorId, it) }
                return
            }
            if (!olderFormat) de.devteck.aeroxchat.call.CallKeys.again(applicationContext, knownContact.trivorId)?.let { sendSilent(deduped.recipientId, knownContact.trivorId, it) }
            if (decodedText.startsWith(DeliveryPass.OK_PREFIX)) {
                if (!olderFormat) DeliveryPass.parseOk(decodedText)?.let { LocalStorageManager.setPassAcked(applicationContext, knownContact.trivorId, it) }
                return
            }
        }

        val existingContacts = LocalStorageManager.getContacts(applicationContext)
        val contact = existingContacts.find { it.trivorId.trim().equals(env.senderId.trim(), ignoreCase = true) }

        if (contact?.isPending == true && !decodedText.startsWith("[TRIVOR_REQUEST") && !decodedText.startsWith("[TRIVOR_CONFIRM") && !decodedText.startsWith("[TRIVOR_REJECT") && !decodedText.startsWith("[TRIVOR_CANCEL")) {
            return
        }

        if (decodedText.startsWith("[TRIVOR_REQUEST")) {
            // Eine Anfrage ist nicht bewiesen und löscht nichts. Der Chat beginnt erst neu, wenn du sie annimmst.
            when (de.devteck.aeroxchat.util.Intros.decideOpenRequest(contact, de.devteck.aeroxchat.util.Intros.waiting(existingContacts))) {
                de.devteck.aeroxchat.util.Intros.OpenRequest.IGNORE -> return
                de.devteck.aeroxchat.util.Intros.OpenRequest.ASK_RESTART -> {
                    LocalStorageManager.updateContact(applicationContext, env.senderId) { it.copy(restartAsked = true, intro = null) }
                    NotificationHelper.showSecureNotification(applicationContext, "Neue Kontaktanfrage")
                    return
                }
                de.devteck.aeroxchat.util.Intros.OpenRequest.ASK -> Unit
            }
            val inner = decodedText.removeSurrounding("[", "]")
            val payload = inner.removePrefix("TRIVOR_REQUEST:")
            val firstColon = payload.indexOf(':')
            val reqName = if (firstColon != -1) payload.substring(0, firstColon).ifBlank { "Kontakt ${env.senderId}" } else "Kontakt ${env.senderId}"
            // Name und Bild eines schon bekannten Kontakts ändert eine unbewiesene Anfrage nicht.
            val avatarB64 = if (firstColon != -1 && contact == null) payload.substring(firstColon + 1).trim() else ""

            var savedAvatarPath: String? = null
            if (avatarB64.isNotBlank()) {
                try {
                    val cleanB64 = avatarB64.replace("\n", "").replace("\r", "").replace(" ", "")
                    val decodedBytes = java.util.Base64.getDecoder().decode(cleanB64)
                    val avatarFile = java.io.File(applicationContext.filesDir, "avatar_${env.senderId}.jpg")
                    de.devteck.aeroxchat.crypto.SecureFileStore.writeBytes(avatarFile, decodedBytes)
                    savedAvatarPath = avatarFile.absolutePath
                } catch (_: Exception) {}
            }

            val currentContactsList = LocalStorageManager.getContacts(applicationContext).toMutableList()
            val existingIdx = currentContactsList.indexOfFirst { it.trivorId == env.senderId }
            if (existingIdx == -1) {
                val newContact = Contact(
                    id = System.currentTimeMillis().toString(),
                    name = reqName,
                    trivorId = env.senderId,
                    publicKeyBase64 = "",
                    isVerified = true,
                    lastMessage = "Möchte Sie als Kontakt hinzufügen",
                    lastMessageTime = "Gerade eben",
                    isPending = true,
                    avatarPath = savedAvatarPath,
                    fullId = env.longId
                )
                currentContactsList.add(0, newContact)
            } else {
                val oldC = currentContactsList[existingIdx]
                currentContactsList[existingIdx] = oldC.copy(
                    isPending = true,
                    isVerified = true,
                    removedByPeer = false,
                    // Er fängt neu an, sein alter Ausweis gilt nicht mehr.
                    call = null,
                    sealedSender = false, passId = 0L, passSentId = 0L, passSentAt = 0L, passAckedId = 0L,
                    lastMessage = "Möchte Sie als Kontakt hinzufügen",
                    lastMessageTime = "Gerade eben",
                    avatarPath = savedAvatarPath ?: oldC.avatarPath
                )
            }
            LocalStorageManager.saveContacts(applicationContext, currentContactsList)
            NotificationHelper.showSecureNotification(applicationContext, reqName)
        } else if (decodedText.startsWith("[TRIVOR_CONFIRM")) {
            if (!de.devteck.aeroxchat.util.Handshake.acceptsConfirm(contact)) return
            val content = decodedText.removePrefix("[TRIVOR_CONFIRM").removePrefix(":").removeSuffix("]")
            val parts = content.split(":", limit = 2)
            val confirmName = parts.getOrNull(0)
            val avatarB64 = parts.getOrNull(1) ?: ""

            var savedAvatarPath: String? = null
            if (avatarB64.isNotBlank()) {
                try {
                    val cleanB64 = avatarB64.replace("\n", "").replace("\r", "").replace(" ", "")
                    val decodedBytes = java.util.Base64.getDecoder().decode(cleanB64)
                    val avatarFile = java.io.File(applicationContext.filesDir, "avatar_${env.senderId}.jpg")
                    de.devteck.aeroxchat.crypto.SecureFileStore.writeBytes(avatarFile, decodedBytes)
                    savedAvatarPath = avatarFile.absolutePath
                } catch (_: Exception) {}
            }

            val currentContactsList = LocalStorageManager.getContacts(applicationContext).toMutableList()
            val existingIdx = currentContactsList.indexOfFirst { it.trivorId.trim().equals(env.senderId.trim(), ignoreCase = true) }
            if (existingIdx == -1) {
                val newContact = Contact(
                    id = System.currentTimeMillis().toString(),
                    name = confirmName.orEmpty().ifBlank { "Kontakt ${env.senderId}" },
                    trivorId = env.senderId,
                    publicKeyBase64 = "",
                    isVerified = true,
                    lastMessage = "Chat gestartet",
                    lastMessageTime = "Gerade eben",
                    isPending = false,
                    avatarPath = savedAvatarPath
                )
                currentContactsList.add(0, newContact)
            } else {
                val oldC = currentContactsList[existingIdx]
                currentContactsList[existingIdx] = oldC.copy(
                    name = confirmName.orEmpty().ifBlank { oldC.name },
                    isPending = false,
                    removedByPeer = false,
                    lastMessage = "Chat gestartet",
                    lastMessageTime = "Gerade eben",
                    avatarPath = savedAvatarPath ?: oldC.avatarPath
                )
            }
            LocalStorageManager.saveContacts(applicationContext, currentContactsList)
            NotificationHelper.showSecureNotification(applicationContext, confirmName.orEmpty().ifBlank { "Kontakt" })
            // Jetzt ist die Anfrage angenommen: eigenes Profil verschlüsselt nachreichen.
            serviceScope.launch { de.devteck.aeroxchat.util.Handshake.sendProfile(applicationContext, networkClient, env.recipientId, env.senderId) }
        } else if (decodedText.startsWith("[TRIVOR_CANCEL_REQUEST")) {
            // Nur eine offene Anfrage lässt sich zurückziehen. Ein bestehender Chat bleibt.
            if (contact != null && (contact.isPending || contact.restartAsked || contact.publicKeyBase64.isBlank())) {
                de.devteck.aeroxchat.util.Intros.endRequest(applicationContext, contact.trivorId)
            }
        } else if (decodedText.startsWith("[TRIVOR_CONTACT_DELETED")) {
            val deleteNotice = "⚠️ Dieser Kontakt hat dich entfernt. Du kannst nur noch den Kontakt löschen."
            val systemMsg = ChatMessage(
                id = env.messageId,
                senderId = env.senderId,
                recipientId = env.recipientId,
                text = deleteNotice,
                msgType = "system",
                timestamp = env.timestamp,
                isFromMe = false
            )
            LocalStorageManager.saveChatMessage(applicationContext, env.senderId, systemMsg)

            val updated = existingContacts.map { c ->
                if (c.trivorId == env.senderId) {
                    c.copy(
                        // Er hat unseren Schlüsselstand gelöscht. Fügt er dich neu hinzu, beginnt alles von vorn.
                        readsV5 = false,
                        ratchet = false,
                        capsSentAt = 0L,
                        call = null,
                        sealedSender = false, passId = 0L, passSentId = 0L, passSentAt = 0L, passAckedId = 0L,
                        removedByPeer = true,
                        lastMessage = "Entfernt",
                        lastMessageTime = LocalStorageManager.formatTimestamp(env.timestamp)
                    )
                } else {
                    c
                }
            }
            LocalStorageManager.saveContacts(applicationContext, updated)
            de.devteck.aeroxchat.crypto.RatchetStore.forget(applicationContext, env.senderId)
            // Auch er soll nicht mehr ohne Absenderangabe schreiben können.
            if ((contact?.passSentId ?: 0L) > 0L) Passes.revoke(applicationContext)
        } else if (decodedText.startsWith("[TRIVOR_ACCOUNT_DELETED")) {
            if (contact != null) {
                val deleteNotice = "⚠️ Dieser Kontakt hat sein Profil endgültig gelöscht."
                val systemMsg = ChatMessage(
                    id = env.messageId,
                    senderId = env.senderId,
                    recipientId = env.recipientId,
                    text = deleteNotice,
                msgType = "system",
                    timestamp = env.timestamp,
                    isFromMe = false
                )
                LocalStorageManager.saveChatMessage(applicationContext, env.senderId, systemMsg)

                val updated = existingContacts.map { c ->
                    if (c.trivorId == env.senderId) {
                        c.copy(
                            isVerified = false,
                            lastMessage = "⚠️ Konto gelöscht",
                            lastMessageTime = LocalStorageManager.formatTimestamp(env.timestamp)
                        )
                    } else {
                        c
                    }
                }
                LocalStorageManager.saveContacts(applicationContext, updated)
            }
        } else if (decodedText.startsWith("[TRIVOR_REJECTED")) {
            if (de.devteck.aeroxchat.util.Handshake.acceptsConfirm(contact)) de.devteck.aeroxchat.util.Intros.endRequest(applicationContext, contact!!.trivorId)
        } else if (decodedText.startsWith("[TRIVOR_MSG_EDITED:")) {
            val inner = decodedText.removeSurrounding("[", "]")
            val payload = inner.removePrefix("TRIVOR_MSG_EDITED:")
            val parts = payload.split(":", limit = 3)
            val msgId = parts.getOrNull(0)?.trim() ?: ""
            val timestampStr = parts.getOrNull(1)?.trim() ?: "0"
            val msgTimestamp = timestampStr.toLongOrNull() ?: 0L
            val newText = parts.getOrNull(2) ?: ""
            if (msgId.isNotBlank() || msgTimestamp > 0L) {
                LocalStorageManager.updateChatMessageText(applicationContext, env.senderId, msgId, newText, msgTimestamp)
            }
        } else if (decodedText.startsWith("[TRIVOR_MSG_DELETED:")) {
            val inner = decodedText.removeSurrounding("[", "]")
            val payload = inner.removePrefix("TRIVOR_MSG_DELETED:")
            val parts = payload.split(":", limit = 2)
            val msgId = parts.getOrNull(0)?.trim() ?: ""
            val timestampStr = parts.getOrNull(1)?.trim() ?: "0"
            val msgTimestamp = timestampStr.toLongOrNull() ?: 0L
            if (msgId.isNotBlank() || msgTimestamp > 0L) {
                LocalStorageManager.markMessageAsDeleted(applicationContext, env.senderId, msgId, msgTimestamp)
            }
        } else if (decodedText.startsWith("[TRIVOR_CHAT_CLEARED")) {
            if (contact != null) {
                val clearNotice = "⚠️ Dieser Chat wurde von Ihrem Kontakt gelöscht."
                val systemMsg = ChatMessage(
                    id = env.messageId,
                    senderId = env.senderId,
                    recipientId = env.recipientId,
                    text = clearNotice,
                    msgType = "system",
                    timestamp = env.timestamp,
                    isFromMe = false
                )
                LocalStorageManager.saveChatMessage(applicationContext, env.senderId, systemMsg)
                LocalStorageManager.clearChatHistoryBeforeTimestamp(applicationContext, env.senderId, env.timestamp)
                LocalStorageManager.saveChatMessage(applicationContext, env.senderId, systemMsg)
            }
        } else if (decodedText.startsWith(de.devteck.aeroxchat.util.ViewOnce.OPENED_PREFIX)) {
            if (contact != null) {
                de.devteck.aeroxchat.util.ViewOnce.parseOpened(decodedText)?.let {
                    LocalStorageManager.markViewOnceOpenedByPeer(applicationContext, env.senderId, it)
                }
            }
        } else if (decodedText.startsWith(de.devteck.aeroxchat.util.Disappearing.READ_PREFIX)) {
            if (contact != null) {
                val ids = de.devteck.aeroxchat.util.Disappearing.parseReadReceipt(decodedText)
                if (ids.isNotEmpty()) LocalStorageManager.startExpiryTimers(applicationContext, env.senderId, ids)
            }
        } else if (decodedText.startsWith(de.devteck.aeroxchat.util.Disappearing.CONTROL_PREFIX)) {
            val ms = de.devteck.aeroxchat.util.Disappearing.parseControl(decodedText)
            if (contact != null && ms != null) {
                val changedSetting = contact.disappearAfterMs != ms
                LocalStorageManager.setDisappearAfter(applicationContext, env.senderId, ms)
                if (changedSetting) LocalStorageManager.saveChatMessage(
                    applicationContext, env.senderId,
                    ChatMessage(
                        id = "disappear_" + env.messageId,
                        senderId = env.senderId,
                        recipientId = env.recipientId,
                        text = "Selbstlöschende Nachrichten: " + de.devteck.aeroxchat.util.Disappearing.label(ms),
                        msgType = "notice",
                        timestamp = env.timestamp,
                        isFromMe = false
                    )
                )
            }
        } else if (decodedText.startsWith("[TRIVOR_PROFILE_UPDATE")) {
            val inner = decodedText.removeSurrounding("[", "]")
            val payload = inner.removePrefix("TRIVOR_PROFILE_UPDATE:")
            val firstColon = payload.indexOf(':')
            if (firstColon != -1) {
                val newName = payload.substring(0, firstColon)
                val avatarB64 = payload.substring(firstColon + 1).trim()

                var savedAvatarPath: String? = null
                if (avatarB64.isNotBlank()) {
                    try {
                        val cleanB64 = avatarB64.replace("\n", "").replace("\r", "").replace(" ", "")
                        val decodedBytes = java.util.Base64.getDecoder().decode(cleanB64)
                        val avatarFile = java.io.File(applicationContext.filesDir, "avatar_${env.senderId}.jpg")
                        de.devteck.aeroxchat.crypto.SecureFileStore.writeBytes(avatarFile, decodedBytes)
                        savedAvatarPath = avatarFile.absolutePath
                    } catch (_: Exception) {}
                }

                if (contact != null) {
                    val updatedName = newName.ifBlank { contact.name }
                    val updatedAvatar = savedAvatarPath ?: contact.avatarPath

                    val updated = existingContacts.map { c ->
                        if (c.trivorId == env.senderId) {
                            c.copy(
                                name = updatedName,
                                avatarPath = updatedAvatar,
                                profileOwed = false
                            )
                        } else {
                            c
                        }
                    }
                    LocalStorageManager.saveContacts(applicationContext, updated)
                    if (contact.profileOwed) serviceScope.launch {
                        de.devteck.aeroxchat.util.Handshake.sendProfile(applicationContext, networkClient, env.recipientId, env.senderId)
                    }
                }
            }
        } else if (decodedText.startsWith(de.devteck.aeroxchat.util.Delivery.PREFIX)) {
            val id = de.devteck.aeroxchat.util.Delivery.parseReceipt(decodedText)
            if (contact != null && id != null) {
                de.devteck.aeroxchat.util.Unacked.remove(applicationContext.filesDir, contact.trivorId, id)
                de.devteck.aeroxchat.util.Outbox.delivered(applicationContext, contact.trivorId, id)
                if (!contact.sendsReceipts) LocalStorageManager.saveContacts(
                    applicationContext,
                    existingContacts.map { if (it.trivorId == contact.trivorId) it.copy(sendsReceipts = true) else it }
                )
            }
        } else {
            if (de.devteck.aeroxchat.util.ReplyText.isUnknownControl(decodedText)) return
            val (actualText, rawReplyQuote) = de.devteck.aeroxchat.util.ReplyText.decode(decodedText)
            val replyQuote = when {
                rawReplyQuote == null -> null
                rawReplyQuote == "Bild" || rawReplyQuote.startsWith("📷") -> "Bild"
                rawReplyQuote == "Video" || rawReplyQuote.startsWith("🎥") -> "Video"
                rawReplyQuote == "Sprachnachricht" || rawReplyQuote.startsWith("🎤") -> "Sprachnachricht"
                rawReplyQuote.startsWith("📄") -> LocalStorageManager.cleanIcons(rawReplyQuote)
                rawReplyQuote.length > 80 && !rawReplyQuote.contains(" ") -> "Medieninhalt"
                else -> rawReplyQuote.take(150)
            }

            val displayLastMsg = when (detectedMsgType) {
                "image" -> "Bild"
                "video" -> "Video"
                "file" -> "Datei"
                "audio" -> "Sprachnachricht"
                else -> actualText
            }
            var newMedia: java.io.File? = null
            val savedMsgText = when (wire.base) {
                "image", "video" -> {
                    val ext = if (wire.base == "video") "mp4" else "jpg"
                    val mediaFile = java.io.File(applicationContext.filesDir, "media_${env.messageId}.$ext")
                    val bytes = try { java.util.Base64.getDecoder().decode(env.encryptedPayloadBase64) } catch (_: IllegalArgumentException) { null }
                    if (bytes != null) {
                        if (!mediaFile.exists()) newMedia = mediaFile
                        try {
                            de.devteck.aeroxchat.crypto.SecureFileStore.writeBytes(mediaFile, bytes)
                        } catch (e: Exception) {
                            throw NotStoredException(e)
                        } finally {
                            de.devteck.aeroxchat.crypto.CryptoManager.wipeMemory(bytes)
                        }
                    }
                    mediaFile.absolutePath
                }
                "audio" -> env.encryptedPayloadBase64
                else -> actualText
            }

            var activeContact = contact
            if (activeContact == null) {
                val newC = Contact(
                    id = System.currentTimeMillis().toString(),
                    name = "Kontakt ${env.senderId}",
                    trivorId = env.senderId,
                    publicKeyBase64 = "",
                    isVerified = true,
                    lastMessage = displayLastMsg,
                    lastMessageTime = LocalStorageManager.formatTimestamp(env.timestamp),
                    isPending = false
                )
                LocalStorageManager.addContact(applicationContext, newC)
                activeContact = newC
            }

            val chatMsg = ChatMessage(
                id = env.messageId,
                senderId = env.senderId,
                recipientId = env.recipientId,
                text = savedMsgText,
                timestamp = env.timestamp,
                isFromMe = false,
                replyToText = replyQuote,
                msgType = detectedMsgType,
                viewOnce = wire.once && (detectedMsgType == "image" || detectedMsgType == "video"),
                durationMs = env.durationMs,
                sentAt = env.sentAt
            )
            // Bestätigt wird nur, was wirklich auf dem Gerät steht. Sonst schickt der Absender sie nie wieder.
            if (!LocalStorageManager.storeIncoming(applicationContext, env.senderId, chatMsg)) {
                newMedia?.delete()
                throw NotStoredException()
            }
            if (rawEnv.messageId.isNotBlank()) {
                de.devteck.aeroxchat.util.Received.record(applicationContext.filesDir, rawEnv.senderId, rawEnv.messageId)
                sendReceipt(env.recipientId, env.senderId, env.messageId)
            }

            val formattedTime = LocalStorageManager.formatTimestamp(env.timestamp)
            val refreshedContacts = LocalStorageManager.getContacts(applicationContext)
            val isCurrentlyInChat = LocalStorageManager.activeChatId?.trim()?.equals(env.senderId.trim(), ignoreCase = true) == true
            val formattedLastMsg = LocalStorageManager.getFormattedLastMessage(applicationContext, env.senderId)
            val updatedContactsList = refreshedContacts.map { c ->
                if (c.trivorId.trim().equals(env.senderId.trim(), ignoreCase = true)) {
                    c.copy(
                        lastMessage = formattedLastMsg,
                        lastMessageTime = formattedTime,
                        unreadCount = if (isCurrentlyInChat) c.unreadCount else c.unreadCount + 1
                    )
                } else {
                    c
                }
            }
            LocalStorageManager.saveContacts(applicationContext, updatedContactsList)

            if (!isCurrentlyInChat) {
                NotificationHelper.showSecureNotification(applicationContext, activeContact.name)
            }
        }
    }

    private fun createForegroundNotification(): Notification {
        val channelId = "trivor_bg_service_channel"
        val channel = NotificationChannel(
            channelId,
            "AeroxChat Hintergrunddienst",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Hält den sicheren Nachrichtendienst im Hintergrund aktiv"
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("AeroxChat")
            .setContentText("Sicherer Nachrichtendienst aktiv")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        current = null
        de.devteck.aeroxchat.tor.Receive.connected = false
        NotificationHelper.hideNoTor(applicationContext)
        synchronized(wakeLock) { try { if (wakeLock.isHeld) wakeLock.release() } catch (_: Exception) {} }
        networkCallback?.let {
            try {
                (getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).unregisterNetworkCallback(it)
            } catch (_: Exception) {}
        }
        networkCallback = null
        webSocketClient?.stop()
        webSocketClient = null
        serviceJob.cancel()
        de.devteck.aeroxchat.tor.Tor.stop()
    }
}
