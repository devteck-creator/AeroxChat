package de.devteck.aeroxchat.util

import android.content.Context
import de.devteck.aeroxchat.crypto.SecureFileStore
import de.devteck.aeroxchat.model.SendStatus
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import de.devteck.aeroxchat.network.SecureNetworkClient
import de.devteck.aeroxchat.network.SendError
import de.devteck.aeroxchat.network.SendFailedException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Regeln für Wiederholungen (reine Funktionen, per Unit-Test geprüft). */
object OutboxPolicy {
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000
    private const val BASE_DELAY_MS = 3_000L
    private const val MAX_DELAY_MS = 5L * 60 * 1000

    /** Wartezeit nach dem n-ten fehlgeschlagenen Versuch: 3 s, 6 s, 12 s … höchstens 5 Minuten. */
    fun backoffMs(attempts: Int): Long {
        val shift = (attempts - 1).coerceIn(0, 10)
        return minOf(BASE_DELAY_MS shl shift, MAX_DELAY_MS)
    }

    fun isExpired(createdAt: Long, now: Long): Boolean = now - createdAt > MAX_AGE_MS
}

/**
 * Warteschlange für Nachrichten, die nicht zugestellt werden konnten (kein Netz, Serverfehler).
 * Sie liegt verschlüsselt auf dem Gerät und wird vom Hintergrunddienst abgearbeitet.
 */
object Outbox {

    private const val FILE_NAME = "trivor_outbox.json"
    private val mutex = Mutex()

    data class Entry(
        val envelope: EncryptedMessageEnvelope,
        val contactId: String?,
        val messageId: String?,
        val createdAt: Long,
        val attempts: Int,
        val nextAttemptAt: Long
    )

    private fun write(o: JSONObject, env: EncryptedMessageEnvelope) {
        o.put("messageId", env.messageId)
        o.put("senderId", env.senderId)
        o.put("recipientId", env.recipientId)
        o.put("payload", env.encryptedPayloadBase64)
        o.put("msgType", env.msgType)
        o.put("durationMs", env.durationMs)
        o.put("timestamp", env.timestamp)
        o.put("pass", env.pass)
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
                nextAttemptAt = o.optLong("nextAttemptAt", 0L)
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
        sendNow(context, client, envelope, contactId, messageId)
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
        val outcome = transmit(app, client, envelope, tracked)
        val error = outcome.error ?: return true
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
            list.add(Entry(outcome.keep, contactId, messageId, now, 1, now + OutboxPolicy.backoffMs(1)))
            save(app, list)
        }
        if (contactId != null && messageId != null) {
            LocalStorageManager.updateMessageSendStatus(app, contactId, messageId, SendStatus.pendingFor(error))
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
        var result = client.sendMessage(wire)
        val rejected = (result.exceptionOrNull() as? SendFailedException)?.error == SendError.PASS_REJECTED
        if (rejected) {
            de.devteck.aeroxchat.crypto.Passes.rejected(app, wire.recipientId, wire.pass)
            envelope.unwrapped?.let { prepared = it }
            // Fragt nach einem neuen Ausweis. Nur Mitteilungen, die der Neuanfang braucht, gehen sofort angemeldet hinaus.
            val again = prepared
            if (again != null && !de.devteck.aeroxchat.crypto.SealedEnvelope.isSealed(again.encryptedPayloadBase64)) {
                e2ee.wire(app, client, again)?.let { result = client.sendMessage(it) }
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
            val now = System.currentTimeMillis()
            val remaining = mutableListOf<Entry>()
            var changed = false
            val knownContacts = LocalStorageManager.getContacts(app).map { it.trivorId }.toSet()
            for (e in list) {
                if (OutboxPolicy.isExpired(e.createdAt, now)) {
                    if (e.contactId != null && e.messageId != null) {
                        LocalStorageManager.updateMessageSendStatus(app, e.contactId, e.messageId, "failed")
                    }
                    changed = true
                    continue
                }
                if (e.contactId != null && e.messageId != null && e.contactId !in knownContacts) {
                    changed = true // Kontakt wurde gelöscht: Chat-Nachricht nicht mehr zustellen
                    continue
                }
                if (!force && e.nextAttemptAt > now) {
                    remaining.add(e)
                    continue
                }
                val error = transmit(app, client, e.envelope, tracked = e.contactId != null && e.messageId != null).error
                if (error == null) {
                    if (e.contactId != null && e.messageId != null) {
                        LocalStorageManager.updateMessageSendStatus(app, e.contactId, e.messageId, "sent")
                    }
                    changed = true
                } else if (error == SendError.TOO_LARGE) {
                    if (e.contactId != null && e.messageId != null) {
                        LocalStorageManager.updateMessageSendStatus(app, e.contactId, e.messageId, SendStatus.FAILED_TOO_LARGE)
                    }
                    changed = true // nicht behalten: wird nie angenommen
                } else {
                    if (e.contactId != null && e.messageId != null) {
                        LocalStorageManager.updateMessageSendStatus(app, e.contactId, e.messageId, SendStatus.pendingFor(error))
                    }
                    val attempts = e.attempts + 1
                    remaining.add(e.copy(attempts = attempts, nextAttemptAt = now + OutboxPolicy.backoffMs(attempts)))
                    changed = true
                }
            }
            if (changed) save(app, remaining)
            remaining.size
        }
    }

    /** Sendet unbestätigte Nachrichten erneut, nur an Kontakte, deren App Bestätigungen schickt. */
    suspend fun resendUnacked(context: Context, client: SecureNetworkClient) {
        val app = context.applicationContext
        val dir = app.filesDir
        // Gesperrt werden keine Bestätigungen verarbeitet: erst danach entscheiden.
        if (de.devteck.aeroxchat.crypto.Vault.isLocked(dir)) return
        val due = Unacked.due(dir)
        if (due.isEmpty()) return
        val contacts = LocalStorageManager.getContacts(app)
        for (m in due) {
            val contact = contacts.firstOrNull { it.trivorId.equals(m.recipientId, ignoreCase = true) }
            if (contact == null || contact.removedByPeer) {
                Unacked.remove(dir, m.recipientId, m.messageId)
                continue
            }
            if (!contact.sendsReceipts) continue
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
            val result = client.sendMessage(wire)
            val error = (result.exceptionOrNull() as? SendFailedException)?.error
            if (error == SendError.PASS_REJECTED) de.devteck.aeroxchat.crypto.Passes.rejected(app, wire.recipientId, wire.pass)
            if (error == SendError.TOO_LARGE) Unacked.remove(dir, m.recipientId, m.messageId)
            else Unacked.reschedule(dir, m, result.isSuccess)
        }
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
