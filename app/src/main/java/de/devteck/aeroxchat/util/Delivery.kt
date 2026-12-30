package de.devteck.aeroxchat.util

import de.devteck.aeroxchat.crypto.SecureFileStore
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Empfangsbestätigung. Der Server hält Nachrichten nur im Arbeitsspeicher, ein Neustart verwirft sie.
 * Deshalb behält der Absender jede Chat-Nachricht, bis der Empfänger sie verschlüsselt bestätigt, und sendet sie
 * bis dahin erneut. Der Empfänger merkt sich die Nachrichten, damit nichts doppelt erscheint.
 */
object Delivery {
    const val PREFIX = "[TRIVOR_DELIVERED:"
    const val MSG_TYPE = "receipt"

    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    internal const val BIG_BYTES = 5 * 1024 * 1024

    /** Beim Wiederverbinden wird dieselbe Nachricht frühestens nach dieser Zeit erneut gesendet. */
    const val RECONNECT_GAP_MS = 10L * 60 * 1000
    private const val HOUR = 60L * 60 * 1000

    /** Mehr wird nicht für Wiederholungen aufgehoben, die ältesten fallen zuerst weg. */
    const val MAX_TOTAL_BYTES = 200L * 1024 * 1024

    fun receiptText(messageId: String) = "$PREFIX$messageId]"

    fun parseReceipt(text: String): String? =
        if (text.startsWith(PREFIX) && text.endsWith("]")) text.substring(PREFIX.length, text.length - 1).ifBlank { null } else null

    /** Wartezeit bis zum nächsten Neuversand: 30 Min, 2 h, 6 h, dann alle 12 h. Große Medien immer 12 h. */
    fun delayMs(resends: Int, size: Int): Long = when {
        size > BIG_BYTES -> 12 * HOUR
        resends <= 0 -> HOUR / 2
        resends == 1 -> 2 * HOUR
        resends == 2 -> 6 * HOUR
        else -> 12 * HOUR
    }

    internal fun hash(a: String, b: String): String =
        MessageDigest.getInstance("SHA-256").digest("${a.uppercase()}|$b".toByteArray(Charsets.UTF_8))
            .take(16).joinToString("") { "%02x".format(it) }
}

/**
 * Gesendete, noch nicht bestätigte Nachrichten: je eine kleine Beschreibung und der verschlüsselte Inhalt. Bei AX5 liegt
 * der Inhaltsschlüssel dabei, damit er sich für eine neue Sitzung neu verpacken lässt (siehe Ratchet.Content).
 */
object Unacked {
    private const val PREFIX = "trivor_unacked_"

    data class Meta(
        val key: String,
        val recipientId: String,
        val messageId: String,
        val createdAt: Long,
        val resends: Int,
        val nextAt: Long,
        val size: Int,
        val sentAt: Long
    )

    private fun metaFile(dir: File, key: String) = File(dir, "$PREFIX$key.json")
    private fun dataFile(dir: File, key: String) = File(dir, "$PREFIX$key.msg")

    private fun writeMeta(dir: File, m: Meta) = SecureFileStore.writeText(
        metaFile(dir, m.key),
        JSONObject().put("recipientId", m.recipientId).put("messageId", m.messageId).put("createdAt", m.createdAt)
            .put("resends", m.resends).put("nextAt", m.nextAt).put("size", m.size).put("sentAt", m.sentAt).toString()
    )

    @Synchronized
    fun all(dir: File): List<Meta> =
        dir.listFiles()?.filter { it.name.startsWith(PREFIX) && it.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
            val key = f.name.removePrefix(PREFIX).removeSuffix(".json")
            try {
                val o = JSONObject(SecureFileStore.readText(f))
                Meta(key, o.getString("recipientId"), o.getString("messageId"), o.getLong("createdAt"),
                    o.getInt("resends"), o.getLong("nextAt"), o.getInt("size"), o.optLong("sentAt", o.getLong("createdAt")))
            } catch (_: Exception) {
                delete(dir, key)
                null
            }
        }

    @Synchronized
    fun put(dir: File, env: EncryptedMessageEnvelope, now: Long = System.currentTimeMillis()): Meta {
        val key = Delivery.hash(env.recipientId, env.messageId)
        val known = all(dir).firstOrNull { it.key == key }
        val size = env.encryptedPayloadBase64.length
        // Eine Zeile Angaben, danach der Inhalt unverändert: Als JSON lägen große Medien mehrfach im Speicher.
        val head = (JSONObject().put("messageId", env.messageId).put("senderId", env.senderId).put("recipientId", env.recipientId)
            .put("msgType", env.msgType).put("durationMs", env.durationMs).put("timestamp", env.timestamp).toString() + "\n").toByteArray(Charsets.UTF_8)
        val payload = env.encryptedPayloadBase64
        val data = ByteArray(head.size + size)
        head.copyInto(data)
        for (i in 0 until size) data[head.size + i] = payload[i].code.toByte() // nur ASCII: Base64 und Punkte
        SecureFileStore.writeBytes(dataFile(dir, key), data)
        val meta = Meta(key, env.recipientId, env.messageId, known?.createdAt ?: now, known?.resends ?: 0,
            now + Delivery.delayMs(known?.resends ?: 0, size), size, now)
        writeMeta(dir, meta)
        trim(dir, keep = key)
        return meta
    }

    private fun trim(dir: File, keep: String) {
        val list = all(dir).sortedBy { it.createdAt }
        var total = list.sumOf { it.size.toLong() }
        for (m in list) {
            if (total <= Delivery.MAX_TOTAL_BYTES) return
            if (m.key == keep) continue
            delete(dir, m.key)
            total -= m.size
        }
    }

    @Synchronized
    fun load(dir: File, m: Meta): EncryptedMessageEnvelope? = try {
        val data = SecureFileStore.readBytes(dataFile(dir, m.key))
        val end = data.indexOf('\n'.code.toByte())
        // Bis 1.9.0 stand der Inhalt mit im JSON.
        val o = JSONObject(if (end < 0) String(data, Charsets.UTF_8) else String(data, 0, end, Charsets.UTF_8))
        EncryptedMessageEnvelope(
            messageId = o.getString("messageId"),
            senderId = o.getString("senderId"),
            recipientId = o.getString("recipientId"),
            encryptedPayloadBase64 = if (end < 0) o.getString("payload") else String(data, end + 1, data.size - end - 1, Charsets.ISO_8859_1),
            ivBase64 = "MOCK_IV",
            signatureBase64 = "MOCK_SIGNATURE",
            timestamp = o.optLong("timestamp", System.currentTimeMillis()),
            msgType = o.optString("msgType", "text"),
            durationMs = o.optLong("durationMs", 0L)
        )
    } catch (e: de.devteck.aeroxchat.crypto.VaultLockedException) {
        throw e // nur gerade nicht lesbar: nicht verwerfen
    } catch (_: Exception) {
        null
    }

    /** Der Kontakt hat seinen Schlüsselstand verloren und Offenes nicht lesen können: alles sofort erneut senden. */
    @Synchronized
    fun retryNow(dir: File, recipientId: String, now: Long = System.currentTimeMillis()) =
        all(dir).filter { it.recipientId.equals(recipientId, ignoreCase = true) }.forEach { writeMeta(dir, it.copy(nextAt = now)) }

    /** Diese eine Nachricht sofort erneut senden, falls sie noch offen ist. */
    @Synchronized
    fun retryNow(dir: File, m: Meta, now: Long = System.currentTimeMillis()) {
        if (metaFile(dir, m.key).exists()) writeMeta(dir, m.copy(nextAt = now))
    }

    /** Entfernt Abgelaufenes und liefert, was jetzt erneut gesendet werden soll. */
    @Synchronized
    fun due(dir: File, now: Long = System.currentTimeMillis()): List<Meta> = all(dir).filter { m ->
        if (now - m.createdAt > Delivery.MAX_AGE_MS) {
            delete(dir, m.key)
            false
        } else m.nextAt <= now
    }.sortedBy { it.createdAt }

    /** Nach einem Versuch: nächsten Termin setzen. Ist die Nachricht inzwischen bestätigt, bleibt sie gelöscht. */
    @Synchronized
    fun reschedule(dir: File, m: Meta, sent: Boolean, now: Long = System.currentTimeMillis()) {
        if (!metaFile(dir, m.key).exists()) return
        val resends = if (sent) m.resends + 1 else m.resends
        val wait = if (sent) Delivery.delayMs(resends, m.size) else 5 * 60_000L
        writeMeta(dir, m.copy(resends = resends, nextAt = now + wait, sentAt = if (sent) now else m.sentAt))
    }

    /**
     * Die Verbindung zum Server steht wieder, er kann neu gestartet sein: kleine Nachrichten vorziehen.
     * Kurz zuvor gesendete werden auf das Ende der Sperrzeit gelegt, große Medien behalten ihren Termin.
     */
    @Synchronized
    fun expedite(dir: File, now: Long = System.currentTimeMillis()) {
        all(dir).filter { it.size <= Delivery.BIG_BYTES }.forEach { m ->
            val at = maxOf(now, m.sentAt + Delivery.RECONNECT_GAP_MS)
            if (at < m.nextAt) writeMeta(dir, m.copy(nextAt = at))
        }
    }

    private fun delete(dir: File, key: String) {
        metaFile(dir, key).delete()
        dataFile(dir, key).delete()
    }

    @Synchronized
    fun remove(dir: File, recipientId: String, messageId: String) = delete(dir, Delivery.hash(recipientId, messageId))

    @Synchronized
    fun removeAllFor(dir: File, recipientId: String) =
        all(dir).filter { it.recipientId.equals(recipientId, ignoreCase = true) }.forEach { delete(dir, it.key) }

    fun isEmpty(dir: File): Boolean = dir.list()?.none { it.startsWith(PREFIX) } ?: true
}

/** Schon verarbeitete Chat-Nachrichten, damit ein Neuversand nicht doppelt erscheint (auch nach App-Neustart). */
object Received {
    private const val FILE_NAME = "trivor_received.json"
    private const val KEEP_MS = Delivery.MAX_AGE_MS + 24L * 60 * 60 * 1000
    private const val MAX_ENTRIES = 3000

    /** Eine erneute Bestätigung frühestens nach dieser Zeit (dieselbe Nachricht kommt oft doppelt an). */
    private const val ACK_AGAIN_MS = 60_000L

    enum class State { NEW, ACK_AGAIN, IGNORE }

    private data class Item(val key: String, val at: Long, val ackedAt: Long)

    private fun load(dir: File): MutableList<Item> {
        val f = File(dir, FILE_NAME)
        if (!f.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(SecureFileStore.readText(f))
            MutableList(arr.length()) { i -> arr.getJSONObject(i).let { Item(it.getString("k"), it.getLong("t"), it.getLong("a")) } }
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun save(dir: File, items: List<Item>) = SecureFileStore.writeText(
        File(dir, FILE_NAME),
        JSONArray().apply { items.forEach { put(JSONObject().put("k", it.key).put("t", it.at).put("a", it.ackedAt)) } }.toString()
    )

    @Synchronized
    fun record(dir: File, senderId: String, messageId: String, now: Long = System.currentTimeMillis()) {
        val key = Delivery.hash(senderId, messageId)
        val items = load(dir).filter { it.key != key && now - it.at <= KEEP_MS }
        save(dir, (items + Item(key, now, now)).takeLast(MAX_ENTRIES))
    }

    @Synchronized
    fun has(dir: File, senderId: String, messageId: String): Boolean =
        messageId.isNotBlank() && Delivery.hash(senderId, messageId).let { key -> load(dir).any { it.key == key } }

    @Synchronized
    fun check(dir: File, senderId: String, messageId: String, now: Long = System.currentTimeMillis()): State {
        if (messageId.isBlank()) return State.NEW
        val items = load(dir)
        val key = Delivery.hash(senderId, messageId)
        val i = items.indexOfFirst { it.key == key }
        if (i == -1) return State.NEW
        if (now - items[i].ackedAt < ACK_AGAIN_MS) return State.IGNORE
        items[i] = items[i].copy(ackedAt = now)
        save(dir, items)
        return State.ACK_AGAIN
    }
}
