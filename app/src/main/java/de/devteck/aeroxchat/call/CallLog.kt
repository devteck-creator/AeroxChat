package de.devteck.aeroxchat.call

import android.content.Context
import de.devteck.aeroxchat.crypto.SecureFileStore
import de.devteck.aeroxchat.crypto.Vault
import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.util.LocalStorageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Wie ein Anruf ausging, für den Hinweis im Chat. */
enum class CallResult {
    OUT_ANSWERED, OUT_UNANSWERED, OUT_DECLINED, OUT_BUSY, IN_ANSWERED, IN_MISSED, IN_DECLINED;

    val outgoing: Boolean get() = name.startsWith("OUT")

    fun text(at: Long, seconds: Long): String {
        val time = "um " + SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(at)) + " Uhr"
        return when (this) {
            OUT_ANSWERED -> "Ausgehender Anruf $time, ${duration(seconds)}"
            OUT_UNANSWERED -> "Anruf $time ohne Antwort"
            OUT_DECLINED -> "Anruf $time abgelehnt"
            OUT_BUSY -> "Anruf $time, besetzt"
            IN_ANSWERED -> "Eingehender Anruf $time, ${duration(seconds)}"
            IN_MISSED -> "Verpasster Anruf $time"
            IN_DECLINED -> "Anruf $time von dir abgelehnt"
        }
    }

    companion object {
        /** 0:07, 12:30, 1:02:03 */
        fun duration(seconds: Long): String {
            val s = seconds.coerceAtLeast(0)
            return if (s >= 3600) "%d:%02d:%02d".format(Locale.ROOT, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(Locale.ROOT, s / 60, s % 60)
        }
    }
}

/**
 * Bekannte Anrufe und Hinweise, die noch in den Chat gehören. Bei gesperrter App ist der Chat nicht beschreibbar, bis dahin
 * stehen sie verschlüsselt in einer eigenen Datei.
 */
internal object CallLog {
    private const val FILE = "trivor_calls.json"
    private const val KEEP = 200

    private var seen: ArrayList<String>? = null
    private var open = ArrayList<JSONObject>()

    private fun file(c: Context) = File(c.applicationContext.filesDir, FILE)

    private fun load(c: Context): ArrayList<String> = seen ?: ArrayList<String>().also { list ->
        try {
            val o = JSONObject(SecureFileStore.readText(file(c)))
            o.getJSONArray("seen").let { a -> for (i in 0 until a.length()) list.add(a.getString(i)) }
            o.getJSONArray("open").let { a -> for (i in 0 until a.length()) open.add(a.getJSONObject(i)) }
        } catch (_: Exception) {
        }
        seen = list
    }

    private fun save(c: Context) = try {
        SecureFileStore.writeText(file(c), JSONObject().put("seen", JSONArray(seen)).put("open", JSONArray(open)).toString())
    } catch (_: Exception) {
    }

    /** false: Diese Nummer kam schon einmal. Ein alter Anruf lässt sich so nicht noch einmal einspielen. */
    @Synchronized
    fun markSeen(c: Context, callId: String): Boolean {
        val list = load(c)
        if (callId in list) return false
        list.add(callId)
        while (list.size > KEEP) list.removeAt(0)
        save(c)
        return true
    }

    @Synchronized
    fun add(c: Context, callId: String, contactId: String, result: CallResult, at: Long, seconds: Long) {
        load(c)
        open.add(JSONObject().put("id", callId).put("who", contactId).put("result", result.name).put("at", at).put("s", seconds))
        save(c)
        flush(c)
    }

    /** Schreibt offene Hinweise in die Chats, sobald das geht. */
    @Synchronized
    fun flush(c: Context) {
        load(c)
        if (open.isEmpty() || Vault.isLocked(c.filesDir)) return
        val done = open.filter { write(c, it) }
        if (done.isEmpty()) return
        open.removeAll(done.toSet())
        save(c)
    }

    private fun write(c: Context, o: JSONObject): Boolean {
        val who = o.getString("who")
        val contact = LocalStorageManager.findContact(c, who) ?: return true // inzwischen gelöscht
        val result = CallResult.valueOf(o.getString("result"))
        val at = o.getLong("at")
        val message = ChatMessage(
            id = "call_" + o.getString("id"),
            senderId = if (result.outgoing) "" else contact.trivorId,
            recipientId = if (result.outgoing) contact.trivorId else "",
            text = result.text(at, o.getLong("s")),
            msgType = "notice",
            timestamp = at,
            isFromMe = result.outgoing,
            // Sind selbstlöschende Nachrichten an, verschwindet auch dieser Hinweis.
            expiresAt = if (contact.disappearAfterMs > 0L) System.currentTimeMillis() + contact.disappearAfterMs else 0L
        )
        if (!LocalStorageManager.saveChatMessage(c, contact.trivorId, message)) return false
        val inChat = LocalStorageManager.activeChatId?.trim().equals(contact.trivorId.trim(), ignoreCase = true)
        val last = LocalStorageManager.getFormattedLastMessage(c, contact.trivorId)
        LocalStorageManager.updateContact(c, contact.trivorId) {
            it.copy(
                lastMessage = last,
                lastMessageTime = LocalStorageManager.formatTimestamp(at),
                unreadCount = if (result == CallResult.IN_MISSED && !inChat) it.unreadCount + 1 else it.unreadCount
            )
        }
        return true
    }

    /** Beim Löschen aller Daten. */
    @Synchronized
    fun forget() {
        seen = null
        open = ArrayList()
    }
}
