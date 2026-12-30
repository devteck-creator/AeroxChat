package de.devteck.aeroxchat.util

import android.content.Context
import de.devteck.aeroxchat.crypto.SecureFileStore
import de.devteck.aeroxchat.model.SendStatus
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.network.SecureNetworkClient
import de.devteck.aeroxchat.network.SendError
import de.devteck.aeroxchat.network.SendFailedException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Regeln für Wiederholungen (reine Funktionen, per Unit-Test geprüft). */
object OutboxPolicy {
    /** So viele wartende Nachrichten gehen gleichzeitig hinaus, jede auf ihrem eigenen Weg. */
    const val PARALLEL = 4
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000
    private const val BASE_DELAY_MS = 3_000L
    private const val MAX_DELAY_MS = 5L * 60 * 1000

    /** Wartezeit nach dem n-ten fehlgeschlagenen Versuch: 3 s, 6 s, 12 s … höchstens 5 Minuten. */
    fun backoffMs(attempts: Int): Long {
        val shift = (attempts - 1).coerceIn(0, 10)
        return minOf(BASE_DELAY_MS shl shift, MAX_DELAY_MS)
    }

    /** Fehlt nur das Netz oder Tor, zählt der Versuch nicht: Sonst wartet die Nachricht noch Minuten, nachdem alles wieder geht. */
    fun nextAttempts(attempts: Int, noWay: Boolean): Int = if (noWay) minOf(attempts, NO_WAY_ATTEMPTS) else attempts + 1

    /** Dann immer nur 3 s bis zum nächsten Versuch. */
    private const val NO_WAY_ATTEMPTS = 1

    fun isExpired(createdAt: Long, now: Long): Boolean = now - createdAt > MAX_AGE_MS
}

/**
 * Warteschlange für Nachrichten, die nicht zugestellt werden konnten (kein Netz, Serverfehler).
 * Sie liegt verschlüsselt auf dem Gerät und wird vom Hintergrunddienst abgearbeitet.
 */
object Outbox {

    private const val FILE_NAME = "trivor_outbox.json"
    const val SLOW_MS = 2_500L
    private const val LARGE = 256 * 1024

    /** Weckt den Hintergrunddienst: Wartendes kann jetzt hinaus, auch wenn es noch nicht wieder an der Reihe wäre. */
    val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private val forced = java.util.concurrent.atomic.AtomicBoolean(false)

    fun force() {
        forced.set(true)
        wake.trySend(Unit)
    }

    internal fun takeForced(): Boolean = forced.getAndSet(false)

    private val mutex = Mutex()

    data class Entry(
        val envelope: EncryptedMessageEnvelope,
        val contactId: String?,
        val messageId: String?,
        val createdAt: Long,
        val attempts: Int,
        val nextAttemptAt: Long,
        /** Der Server hat sie schon, nur der Status ließ sich gesperrt nicht ändern. Der Inhalt fehlt dann. */
        val done: Boolean = false
    ) {
        fun asDone() = copy(envelope = envelope.copy(encryptedPayloadBase64 = "", unwrapped = null), done = true)
    }

    /** Seit dem Start vom Empfänger bestätigt: Weitere Versuche sind überflüssig, und „wird gesendet“ wäre falsch. */
    internal class Arrived(private val max: Int = 500) {
        private val keys = LinkedHashSet<String>()

        @Synchronized
        fun add(contactId: String, messageId: String) {
            keys.add(Delivery.hash(contactId, messageId))
            while (keys.size > max) keys.remove(keys.first())
        }

        @Synchronized
        fun has(contactId: String?, messageId: String?): Boolean =
            contactId != null && messageId != null && Delivery.hash(contactId, messageId) in keys
    }

    private val arrived = Arrived()

    /** Der Empfänger hat die Nachricht. Der Absender weiß das manchmal nicht, wenn die Antwort des Servers verloren ging. */
    fun delivered(context: Context, contactId: String, messageId: String) {
        arrived.add(contactId, messageId)
        LocalStorageManager.updateMessageSendStatus(context.applicationContext, contactId, messageId, SendStatus.DELIVERED)
    }

    /**
     * Das Handy des Empfängers hat die Nachricht eben gespeichert: zweiter Haken. Aufgehoben bleibt sie trotzdem, bis die
     * verschlüsselte Bestätigung kommt. Erst die sagt, dass sie sich auch lesen ließ.
     */
    private fun reached(app: Context, contactId: String, messageId: String) = try {
        LocalStorageManager.updateMessageSendStatus(app, contactId, messageId, SendStatus.DELIVERED)
    } catch (_: Exception) {}

    /** Eine Bestätigung kann den Status zugleich ändern: Danach darf hier nichts anderes mehr stehen bleiben. */
    private fun setStatus(app: Context, contactId: String, messageId: String, value: String) {
        LocalStorageManager.updateMessageSendStatus(app, contactId, messageId, if (arrived.has(contactId, messageId)) SendStatus.DELIVERED else value)
        if (arrived.has(contactId, messageId)) LocalStorageManager.updateMessageSendStatus(app, contactId, messageId, SendStatus.DELIVERED)
    }

    private fun write(o: JSONObject, env: EncryptedMessageEnvelope) {
        o.put("messageId", env.messageId)
        o.put("senderId", env.senderId)
        o.put("recipientId", env.recipientId)
        o.put("payload", env.encryptedPayloadBase64)
        o.put("msgType", env.msgType)
        o.put("durationMs", env.durationMs)
        o.put("timestamp", env.timestamp)
        o.put("pass", env.pass)
        if (env.sentAt > 0L) o.put("sentAt", env.sentAt)
        if (env.longId.isNotEmpty()) o.put("longId", env.longId)
        env.unwrapped?.let { inner -> o.put("unwrapped", JSONObject().also { write(it, inner) }) }
    }

    private fun read(o: JSONObject): EncryptedMessageEnvelope = EncryptedMessageEnvelope(
        messageId = o.optString("messageId", ""),
        senderId = o.optString("senderId", ""),
        recipientId = o.optString("recipientId", ""),
        encryptedPayloadBase64 = o.optString("payload", ""),
        ivBase64 = "MOCK_IV",
        signatureBase64 = "MOCK_SIGNATURE",
        timestamp = o.optLong("timestamp", System.currentTimeMillis()),
        msgType = o.optString("msgType", "text"),
        durationMs = o.optLong("durationMs", 0L),
        pass = o.optString("pass", ""),
        sentAt = o.optLong("sentAt", 0L),
        longId = o.optString("longId", ""),
        unwrapped = o.optJSONObject("unwrapped")?.let { read(it) }
    )

    fun toJson(entries: List<Entry>): String {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(JSONObject().apply {
                write(this, e.envelope)
                put("contactId", e.contactId ?: "")
                put("trackedId", e.messageId ?: "")
                put("createdAt", e.createdAt)
                put("attempts", e.attempts)
                put("nextAttemptAt", e.nextAttemptAt)
                if (e.done) put("done", true)
            })
        }
        return arr.toString()
    }

    fun fromJson(json: String): List<Entry> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Entry(
                envelope = read(o),
                contactId = o.optString("contactId", "").ifBlank { null },
                messageId = o.optString("trackedId", "").ifBlank { null },
                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                attempts = o.optInt("attempts", 0),
                nextAttemptAt = o.optLong("nextAttemptAt", 0L),
                done = o.optBoolean("done", false)
            )
        }
    }

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    private fun load(context: Context): MutableList<Entry> {
        val f = file(context)
        if (!f.exists()) return mutableListOf()
        return try {
            fromJson(SecureFileStore.readText(f)).toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun save(context: Context, entries: List<Entry>) {
        val f = file(context)
        try {
            if (entries.isEmpty()) {
                if (f.exists()) f.delete()
            } else {
                SecureFileStore.writeText(f, toJson(entries))
            }
        } catch (e: Exception) {
            android.util.Log.e("Outbox", "Speichern fehlgeschlagen: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Sendet sofort. Schlägt das fehl, kommt die Nachricht in die Warteschlange und die zugehörige
     * Chat-Nachricht (falls angegeben) bekommt den Status "pending".
     * Gibt true zurück, wenn der Server sie angenommen hat.
     */
    suspend fun send(
        context: Context,
        client: SecureNetworkClient,
        envelope: EncryptedMessageEnvelope,
        contactId: String? = null,
        messageId: String? = null
    ): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val sentAt = if (contactId == null || messageId == null) 0L else MessageOrder.sentAt(LocalStorageManager.getChatMessages(context, contactId), messageId)
        // Die Adresse gleich festhalten: Bis zum nächsten Versuch kann der Kontakt gelöscht sein.
        val longId = de.devteck.aeroxchat.network.WireId.fullOrBlank(de.devteck.aeroxchat.crypto.E2ee.address(context, envelope))
        sendNow(context, client, envelope.copy(sentAt = sentAt, longId = longId), contactId, messageId)
    }

    private suspend fun sendNow(
        context: Context,
        client: SecureNetworkClient,
        envelope: EncryptedMessageEnvelope,
        contactId: String?,
        messageId: String?
    ): Boolean {
        val app = context.applicationContext
        forgetWithdrawn(app, envelope)
        if (contactId != null && messageId != null &&
            LocalStorageManager.getContacts(app).firstOrNull { it.trivorId == contactId }?.removedByPeer == true
        ) {
            LocalStorageManager.updateMessageSendStatus(app, contactId, messageId, "failed")
            return false
        }
        // Selbstlöschender Chat: Einstellung vor jeder Nachricht still mitschicken, damit sie beim Kontakt sicher gilt.
        if (contactId != null && messageId != null) {
            val ms = LocalStorageManager.getContacts(app).firstOrNull { it.trivorId == contactId }?.disappearAfterMs ?: 0L
            if (ms > 0L) {
                val b64 = android.util.Base64.encodeToString(
                    de.devteck.aeroxchat.util.Disappearing.controlText(ms).toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP
                )
                try {
                    transmit(app, client,
                        EncryptedMessageEnvelope(
                            messageId = java.util.UUID.randomUUID().toString(),
                            senderId = envelope.senderId,
                            recipientId = envelope.recipientId,
                            encryptedPayloadBase64 = b64,
                            ivBase64 = "MOCK_IV",
                            signatureBase64 = "MOCK_SIGNATURE"
                        )
                    )
                } catch (_: Exception) {}
            }
        }
        val tracked = contactId != null && messageId != null
        // Über Tor dauert es länger: nach kurzer Zeit zeigen, dass die Nachricht noch unterwegs ist.
        val shown = java.util.concurrent.atomic.AtomicBoolean(false)
        val outcome = kotlinx.coroutines.coroutineScope {
            val hint = if (!tracked) null else launch {
                kotlinx.coroutines.delay(SLOW_MS)
                shown.set(true)
                try { setStatus(app, contactId!!, messageId!!, SendStatus.PENDING) } catch (_: Exception) {}
            }
            try { transmit(app, client, envelope, tracked) } finally { hint?.cancelAndJoin() }
        }
        val error = outcome.error
        if (error != null && arrived.has(contactId, messageId)) return true // die Bestätigung war schneller als die Antwort des Servers
        if (error == null) {
            if (!shown.get()) return true
            if (!de.devteck.aeroxchat.crypto.Vault.isLocked(app.filesDir)) {
                LocalStorageManager.updateMessageSendStatus(app, contactId!!, messageId!!, SendStatus.SENT)
                return true
            }
            // Inzwischen gesperrt, der Status lässt sich nicht ändern: nach dem Entsperren nachtragen.
        }
        if (error == SendError.TOO_LARGE) {
            // Wird nie angenommen, also gar nicht erst einreihen.
            if (contactId != null && messageId != null) {
                LocalStorageManager.updateMessageSendStatus(app, contactId, messageId, SendStatus.FAILED_TOO_LARGE)
            }
            return false
        }
        val now = System.currentTimeMillis()
        mutex.withLock {
            val list = load(app)
            // Schon verschlüsselt einreihen: Der Kontakt kann bis zum nächsten Versuch gelöscht sein.
            // Chat-Nachrichten dagegen so, dass sie sich für eine neue Sitzung neu verpacken lassen.
            val entry = Entry(if (error == null) envelope else outcome.keep, contactId, messageId, now, 1, now + OutboxPolicy.backoffMs(1))
            list.add(if (error == null) entry.asDone() else entry)
            save(app, list)
        }
        if (error == null) return true
        if (contactId != null && messageId != null) {
            setStatus(app, contactId, messageId, SendStatus.pendingFor(error))
        }
        return false
    }

    /** [error] = null: vom Server angenommen. Sonst ist [keep] der Umschlag, mit dem es später weitergeht. */
    private class Outcome(val error: SendError?, val keep: EncryptedMessageEnvelope)

    /**
     * Verschlüsselt (wo nötig) und sendet. Fehlen die Schlüssel des Empfängers, schlägt der Versuch fehl und wird später
     * wiederholt. Große Medien liegen dabei möglichst nur einmal im Speicher.
     */
    private suspend fun transmit(app: Context, client: SecureNetworkClient, envelope: EncryptedMessageEnvelope, tracked: Boolean = false): Outcome {
        val e2ee = de.devteck.aeroxchat.crypto.E2ee
        val dir = app.filesDir
        var prepared: EncryptedMessageEnvelope? = e2ee.prepareOutgoing(app, client, envelope) ?: return Outcome(SendError.OTHER, envelope)
        val payload = prepared!!.encryptedPayloadBase64
        // Chat-Nachrichten aufheben, bis der Empfänger sie bestätigt. Vor dem Senden, damit die Bestätigung nicht schneller ist.
        // Aufgehoben wird die Form, die sich bei AX5 für eine neue Sitzung neu verpacken lässt.
        val meta = if (tracked && (de.devteck.aeroxchat.crypto.MessageCrypto.isSealed(payload) || de.devteck.aeroxchat.crypto.Ratchet.isPacked(payload))) {
            try { Unacked.put(dir, prepared!!) } catch (_: Exception) { null }
        } else null
        val wire = e2ee.wire(app, client, prepared!!)
        if (wire == null) {
            if (meta != null) Unacked.remove(dir, meta.recipientId, meta.messageId)
            return Outcome(SendError.OTHER, prepared!!)
        }
        // Liegt die Nachricht auf dem Gerät, muss sie während der Übertragung nicht doppelt im Speicher bleiben.
        if (meta != null) prepared = null
        var result = client.sendMessage(wire, e2ee.address(app, wire), if (tracked) ({ reached(app, envelope.recipientId, envelope.messageId) }) else null) { tracked && arrived.has(envelope.recipientId, envelope.messageId) }
        val rejected = (result.exceptionOrNull() as? SendFailedException)?.error == SendError.PASS_REJECTED
        if (rejected) {
            de.devteck.aeroxchat.crypto.Passes.rejected(app, wire.recipientId, wire.pass)
            envelope.unwrapped?.let { prepared = it }
            // Fragt nach einem neuen Ausweis. Nur Mitteilungen, die der Neuanfang braucht, gehen sofort angemeldet hinaus.
            val again = prepared
            if (again != null && !de.devteck.aeroxchat.crypto.SealedEnvelope.isSealed(again.encryptedPayloadBase64)) {
                e2ee.wire(app, client, again)?.let { result = client.sendMessage(it, e2ee.address(app, it)) }
            }
        }
        if (result.isSuccess) {
            val kind = e2ee.kindOfPlainPayload(envelope.encryptedPayloadBase64)
            if (kind == de.devteck.aeroxchat.crypto.E2ee.Kind.REQUEST || kind == de.devteck.aeroxchat.crypto.E2ee.Kind.CONFIRM) {
                e2ee.sendKeys(app, client, envelope.senderId, envelope.recipientId)
            }
            return Outcome(null, wire)
        }
        // Mit einem abgelehnten Ausweis ist die fertige Hülle wertlos: später neu verpacken.
        val keep = if (!tracked && !rejected) wire.copy(unwrapped = wire.unwrapped ?: prepared?.takeIf { wire.pass.isNotEmpty() && it !== wire }) else prepared
            ?: try { meta?.let { Unacked.load(dir, it) } } catch (_: Exception) { null }
            ?: envelope
        if (meta != null) Unacked.remove(dir, meta.recipientId, meta.messageId)
        return Outcome((result.exceptionOrNull() as? SendFailedException)?.error ?: SendError.OTHER, keep)
    }

    /** Versucht fällige Einträge erneut (mit force auch noch nicht fällige, z. B. sobald wieder Netz da ist). Gibt die Zahl der noch wartenden Einträge zurück. */
    suspend fun flush(context: Context, client: SecureNetworkClient, force: Boolean = false): Int {
        val app = context.applicationContext
        return mutex.withLock {
            val list = load(app)
            if (list.isEmpty()) return@withLock 0
            // Gesperrt fehlen Empfangsschlüssel und Verlauf: erst nach dem Entsperren senden.
            if (de.devteck.aeroxchat.crypto.Vault.isLocked(app.filesDir)) return@withLock list.size
            if (!de.devteck.aeroxchat.tor.Tor.hasNetwork()) return@withLock list.size
            val run = Flush(app, client, force, System.currentTimeMillis(), LocalStorageManager.getContacts(app).map { it.trivorId }.toSet())
            val after = batches(list, OutboxPolicy.PARALLEL).flatMap { batch ->
                kotlinx.coroutines.coroutineScope { batch.map { e -> async { run.attempt(e) } }.awaitAll() }
            }
            if (after != list.toList<Entry?>()) save(app, after.filterNotNull())
            after.count { it != null }
        }
    }

    /**
     * Teilt die Warteschlange in Gruppen, die gleichzeitig hinausdürfen. Nur Chat-Nachrichten: Ihre Reihenfolge stellt der
     * Empfänger her. Mitteilungen wie „bearbeitet“ oder „Chat geleert“ gehen allein, nach allem davor und vor allem danach.
     * Große Medien ebenso, damit nicht mehrere zugleich im Speicher liegen.
     */
    internal fun batches(entries: List<Entry>, max: Int): List<List<Entry>> {
        val out = mutableListOf<MutableList<Entry>>()
        var open = false
        for (e in entries) {
            val alone = e.messageId == null || e.contactId == null || e.envelope.encryptedPayloadBase64.length > LARGE
            if (alone || !open || out.last().size >= max) out.add(mutableListOf(e)) else out.last().add(e)
            open = !alone
        }
        return out
    }

    private class Flush(val app: Context, val client: SecureNetworkClient, val force: Boolean, val now: Long, val knownContacts: Set<String>) {
        private val torDown = java.util.concurrent.atomic.AtomicBoolean(false)

        /** Gibt zurück, was von dem Eintrag in der Warteschlange bleibt, null = nichts. */
        suspend fun attempt(e: Entry): Entry? {
            val tracked = e.contactId != null && e.messageId != null
            fun status(value: String) {
                if (tracked) setStatus(app, e.contactId!!, e.messageId!!, value)
            }
            if (e.done || arrived.has(e.contactId, e.messageId)) {
                if (de.devteck.aeroxchat.crypto.Vault.isLocked(app.filesDir)) return e
                status(SendStatus.SENT)
                return null
            }
            if (OutboxPolicy.isExpired(e.createdAt, now)) {
                status("failed")
                return null
            }
            if (tracked && e.contactId !in knownContacts) return null // Kontakt wurde gelöscht: Chat-Nachricht nicht mehr zustellen
            // Tor war eben nicht erreichbar oder die App wurde inzwischen gesperrt: den Rest beim nächsten Mal.
            if (torDown.get() || de.devteck.aeroxchat.crypto.Vault.isLocked(app.filesDir)) return e
            if (!force && e.nextAttemptAt > now) return e
            val error = transmit(app, client, e.envelope, tracked = tracked).error
            if (error == SendError.NO_TOR) torDown.set(true)
            // Während des Sendens gesperrt: Status nicht änderbar. Nach dem Entsperren nachtragen, nicht noch einmal senden.
            if (e.messageId != null && de.devteck.aeroxchat.crypto.Vault.isLocked(app.filesDir)) return if (error == null) e.asDone() else e
            if (error == null) {
                status("sent")
                return null
            }
            if (error == SendError.TOO_LARGE) {
                status(SendStatus.FAILED_TOO_LARGE)
                return null // nicht behalten: wird nie angenommen
            }
            status(SendStatus.pendingFor(error))
            if (arrived.has(e.contactId, e.messageId)) return null
            val attempts = OutboxPolicy.nextAttempts(e.attempts, noWay = error == SendError.NO_TOR || !de.devteck.aeroxchat.tor.Tor.hasNetwork())
            return e.copy(attempts = attempts, nextAttemptAt = System.currentTimeMillis() + OutboxPolicy.backoffMs(attempts))
        }
    }

    private var resumed = false

    /** Nie ganz hinausgegangen: auch dann nachholen, wenn der Kontakt noch nie etwas bestätigt hat. */
    private val interrupted: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Einmal je Start: Wurde die App mitten im Senden beendet, die Nachricht gleich nachholen statt erst nach Minuten. */
    fun resumeInterrupted(context: Context) {
        val app = context.applicationContext
        val dir = app.filesDir
        if (resumed || de.devteck.aeroxchat.crypto.Vault.isLocked(dir)) return
        resumed = true
        val started = System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime())
        val old = Unacked.all(dir).filter { it.sentAt < started }
        if (old.isEmpty()) return
        val waiting = load(app).mapNotNull { it.messageId }.toSet()
        val contacts = LocalStorageManager.getContacts(app)
        old.filter { it.messageId !in waiting }.groupBy { it.recipientId }.forEach { (to, list) ->
            val contact = contacts.firstOrNull { it.trivorId.equals(to, ignoreCase = true) } ?: return@forEach
            val open = LocalStorageManager.getChatMessages(app, contact.trivorId).filter { it.sendStatus.startsWith(SendStatus.PENDING) }.map { it.id }.toSet()
            list.filter { it.messageId in open }.forEach {
                interrupted.add(it.key)
                Unacked.retryNow(dir, it)
            }
        }
    }

    /** Sendet unbestätigte Nachrichten erneut, nur an Kontakte, deren App Bestätigungen schickt. */
    /** @return true, wenn Tor (noch) nicht erreichbar war und deshalb etwas liegen blieb. */
    suspend fun resendUnacked(context: Context, client: SecureNetworkClient): Boolean {
        val app = context.applicationContext
        val dir = app.filesDir
        // Gesperrt werden keine Bestätigungen verarbeitet: erst danach entscheiden.
        if (de.devteck.aeroxchat.crypto.Vault.isLocked(dir)) return false
        val due = Unacked.due(dir)
        if (due.isEmpty()) return false
        val contacts = LocalStorageManager.getContacts(app)
        for (m in due) {
            val contact = contacts.firstOrNull { it.trivorId.equals(m.recipientId, ignoreCase = true) }
            if (contact == null || contact.removedByPeer) {
                Unacked.remove(dir, m.recipientId, m.messageId)
                continue
            }
            if (!contact.sendsReceipts && m.key !in interrupted) continue
            val env = Unacked.load(dir, m)
            if (env == null) {
                Unacked.remove(dir, m.recipientId, m.messageId)
                continue
            }
            val wire = de.devteck.aeroxchat.crypto.E2ee.wire(app, client, env)
            if (wire == null) {
                Unacked.reschedule(dir, m, sent = false)
                continue
            }
            val result = client.sendMessage(wire, de.devteck.aeroxchat.crypto.E2ee.address(app, wire), { reached(app, contact.trivorId, m.messageId) })
            val error = (result.exceptionOrNull() as? SendFailedException)?.error
            // Kein Fehlversuch: Der Termin bleibt, auch die übrigen kommen beim nächsten Mal.
            if (error == SendError.NO_TOR) {
                // Noch nie hinausgegangen: anzeigen, worauf sie wartet, damit die Rückfrage im Chat erscheint.
                if (m.key in interrupted) try {
                    LocalStorageManager.updateMessageSendStatus(app, contact.trivorId, m.messageId, SendStatus.PENDING_NO_TOR)
                } catch (_: Exception) {}
                return true
            }
            if (error == SendError.PASS_REJECTED) de.devteck.aeroxchat.crypto.Passes.rejected(app, wire.recipientId, wire.pass)
            if (error == SendError.TOO_LARGE) Unacked.remove(dir, m.recipientId, m.messageId)
            else Unacked.reschedule(dir, m, result.isSuccess)
            if (result.isSuccess) {
                interrupted.remove(m.key)
                // Sonst bliebe „wird gesendet“ stehen, wenn die App mitten im ersten Versuch beendet wurde.
                try { LocalStorageManager.updateMessageSendStatus(app, contact.trivorId, m.messageId, SendStatus.SENT) } catch (_: Exception) {}
            }
        }
        return false
    }

    /** Gelöschte oder geänderte Nachrichten dürfen nicht in alter Fassung erneut gesendet werden. */
    private fun forgetWithdrawn(app: Context, envelope: EncryptedMessageEnvelope) {
        if (de.devteck.aeroxchat.crypto.MessageCrypto.isSealed(envelope.encryptedPayloadBase64)) return
        val text = try {
            String(java.util.Base64.getMimeDecoder().decode(envelope.encryptedPayloadBase64.take(400).let { it.take(it.length / 4 * 4) }), Charsets.UTF_8)
        } catch (_: Exception) {
            return
        }
        val to = envelope.recipientId
        listOf("[TRIVOR_MSG_DELETED:", "[TRIVOR_MSG_EDITED:").firstOrNull { text.startsWith(it) }?.let {
            Unacked.remove(app.filesDir, to, text.removePrefix(it).substringBefore(':').trim())
            return
        }
        if (text.startsWith("[TRIVOR_CHAT_CLEARED") || text.startsWith("[TRIVOR_CONTACT_DELETED") || text.startsWith("[TRIVOR_ACCOUNT_DELETED")) {
            Unacked.removeAllFor(app.filesDir, to)
        }
    }

    /** Verwirft wartende Chat-Nachrichten an einen gelöschten Kontakt (Steuernachrichten bleiben). */
    suspend fun dropTrackedFor(context: Context, contactId: String) {
        val app = context.applicationContext
        Unacked.removeAllFor(app.filesDir, contactId)
        mutex.withLock {
            val list = load(app)
            val kept = list.filterNot { it.contactId == contactId && it.messageId != null }
            if (kept.size != list.size) save(app, kept)
        }
    }

    fun hasPending(context: Context): Boolean = file(context.applicationContext).exists()
}
