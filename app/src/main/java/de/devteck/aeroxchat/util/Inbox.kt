package de.devteck.aeroxchat.util

import de.devteck.aeroxchat.crypto.SecureFileStore
import de.devteck.aeroxchat.network.EncryptedMessageEnvelope
import org.json.JSONObject
import java.io.File

/**
 * Briefkasten für Nachrichten, die bei gesperrtem Tresor eintreffen: ein Umschlag je Datei, unverändert.
 * Der Inhalt ist weiter Ende-zu-Ende-verschlüsselt, und die Schlüssel dafür liegen im gesperrten Tresor.
 */
object Inbox {
    private const val PREFIX = "trivor_inbox_"
    private var counter = 0

    @Synchronized
    fun put(dir: File, env: EncryptedMessageEnvelope, now: Long = System.currentTimeMillis()) {
        // Ein erneut gesendetes Exemplar derselben Nachricht nur einmal aufheben.
        val tag = if (env.messageId.isBlank()) "" else "_" + Delivery.hash(env.senderId, env.messageId)
        if (tag.isNotEmpty() && files(dir).any { it.name.endsWith("$tag.json") }) return
        // Der Name legt die Reihenfolge fest.
        val name = PREFIX + "%015d_%06d".format(java.util.Locale.ROOT, now, counter++ % 1_000_000) + tag + ".json"
        val o = JSONObject()
            .put("messageId", env.messageId)
            .put("senderId", env.senderId)
            .put("recipientId", env.recipientId)
            .put("iv", env.ivBase64)
            .put("signature", env.signatureBase64)
            .put("timestamp", env.timestamp)
            .put("msgType", env.msgType)
            .put("durationMs", env.durationMs)
            .put("longId", env.longId)
        // Eine Zeile Angaben, danach der Inhalt: Als JSON lägen große Medien mehrfach im Speicher.
        val head = (o.toString() + "\n").toByteArray(Charsets.UTF_8)
        SecureFileStore.writeBytes(File(dir, name), head + env.encryptedPayloadBase64.toByteArray(Charsets.UTF_8))
    }

    private fun files(dir: File): List<File> =
        dir.listFiles()?.filter { it.name.startsWith(PREFIX) && it.name.endsWith(".json") }?.sortedBy { it.name }.orEmpty()

    fun isEmpty(dir: File): Boolean = files(dir).isEmpty()

    /** Verarbeitet alle Umschläge der Reihe nach. Eine Datei verschwindet erst, wenn [handle] true liefert. */
    fun drain(dir: File, handle: (EncryptedMessageEnvelope) -> Boolean) {
        for (file in files(dir)) {
            val env = try {
                val data = SecureFileStore.readBytes(file)
                val end = data.indexOf('\n'.code.toByte())
                // Bis 1.9.0 stand der Inhalt mit im JSON.
                val o = JSONObject(if (end < 0) String(data, Charsets.UTF_8) else String(data, 0, end, Charsets.UTF_8))
                EncryptedMessageEnvelope(
                    messageId = o.getString("messageId"),
                    senderId = o.getString("senderId"),
                    recipientId = o.getString("recipientId"),
                    encryptedPayloadBase64 = if (end < 0) o.getString("payload") else String(data, end + 1, data.size - end - 1, Charsets.UTF_8),
                    ivBase64 = o.optString("iv", ""),
                    signatureBase64 = o.optString("signature", ""),
                    timestamp = o.getLong("timestamp"),
                    msgType = o.optString("msgType", "text"),
                    durationMs = o.optLong("durationMs", 0L),
                    longId = o.optString("longId", "")
                )
            } catch (_: Exception) {
                file.delete() // unlesbar: kann nie verarbeitet werden
                continue
            } catch (_: OutOfMemoryError) {
                file.delete() // zu groß für den freien Speicher: Der Absender sendet sie erneut
                continue
            }
            if (!handle(env)) return
            file.delete()
        }
    }
}
