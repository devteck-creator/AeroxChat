package de.devteck.aeroxchat.ui.chat

import de.devteck.aeroxchat.model.ChatMessage
import org.json.JSONObject
import java.util.Locale

/**
 * Suche in einem Chat. Reine Logik ohne Oberfläche, damit sie ohne Gerät getestet werden kann.
 * Gesucht wird nur in Texten und Dateinamen, nie in Bildern, Videos oder Sprachnachrichten.
 */
object ChatSearch {

    /** Der Text, in dem gesucht wird, oder null, wenn die Nachricht nicht durchsuchbar ist. */
    fun searchableText(msg: ChatMessage): String? {
        if (msg.isDeleted) return null
        if (msg.msgType == "system" || msg.msgType == "notice") return null
        if (msg.text.startsWith("[TRIVOR_") || msg.text.startsWith("⚠️") || msg.timestamp <= 1000L) return null
        return when (msg.msgType) {
            "image", "video", "audio" -> null
            "file" -> try {
                JSONObject(msg.text).optString("filename", "").ifBlank { null }
            } catch (_: Exception) {
                null
            }
            else -> {
                // Lange Zeichenfolgen ohne Leerzeichen sind Daten (zum Beispiel Base64), kein Text.
                if (de.devteck.aeroxchat.util.LocalStorageManager.looksLikeBase64Data(msg.text, 200)) null else msg.text
            }
        }
    }

    private fun norm(s: String) = s.lowercase(Locale.ROOT)

    /** Bereiche in [text], die [query] enthalten (Groß-/Kleinschreibung egal, ohne Überlappung). */
    fun highlightRanges(text: String, query: String): List<IntRange> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val hay = norm(text)
        val needle = norm(q)
        // Beim Kleinschreiben kann sich die Länge ändern (selten). Dann lieber nichts markieren als falsch.
        if (hay.length != text.length) return emptyList()
        val out = mutableListOf<IntRange>()
        var from = 0
        while (from <= hay.length - needle.length) {
            val i = hay.indexOf(needle, from)
            if (i < 0) break
            out.add(i until i + needle.length)
            from = i + needle.length
        }
        return out
    }

    /** IDs der Nachrichten mit Treffer, in zeitlicher Reihenfolge (älteste zuerst). */
    fun findMatches(messages: List<ChatMessage>, query: String): List<String> {
        if (query.trim().isEmpty()) return emptyList()
        return messages.sortedBy { it.timestamp }.filter { m ->
            val t = searchableText(m)
            t != null && highlightRanges(t, query).isNotEmpty()
        }.map { it.id }
    }

    /** Nächster Treffer nach [current] in Richtung [older] (true = ältere), mit Umbruch an den Enden. */
    fun step(current: Int, count: Int, older: Boolean): Int {
        if (count <= 0) return 0
        return if (older) (current - 1 + count) % count else (current + 1) % count
    }

    /** Ein Treffer in der Suche über alle Chats. */
    data class GlobalHit(
        val contactId: String,
        val messageId: String,
        val timestamp: Long,
        val isFromMe: Boolean,
        /** Kurzer Ausschnitt um den Treffer, einzeilig. */
        val snippet: String,
        /** Bereich des Suchbegriffs im Ausschnitt. */
        val highlight: IntRange
    )

    /** Einzeiliger Ausschnitt mit etwas Text vor und nach dem ersten Treffer, Auslassungen mit "…". */
    fun snippet(text: String, query: String, radius: Int = 40): Pair<String, IntRange>? {
        val flat = text.replace('\n', ' ').replace('\r', ' ')
        val first = highlightRanges(flat, query).firstOrNull() ?: return null
        val start = (first.first - radius).coerceAtLeast(0)
        val end = (first.last + 1 + radius).coerceAtMost(flat.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < flat.length) "…" else ""
        val body = flat.substring(start, end)
        val shift = prefix.length - start
        return (prefix + body + suffix) to ((first.first + shift)..(first.last + shift))
    }

    /**
     * Sucht in allen Chats (Map: Kontakt-ID zu Nachrichten). Neueste Treffer zuerst, höchstens [limit].
     * Abgelaufene selbstlöschende Nachrichten zählen nicht. Kürzere Suchbegriffe als [minLength] liefern nichts.
     */
    fun searchAll(
        chats: Map<String, List<ChatMessage>>,
        query: String,
        now: Long = System.currentTimeMillis(),
        limit: Int = 50,
        minLength: Int = 2
    ): List<GlobalHit> {
        val q = query.trim()
        if (q.length < minLength) return emptyList()
        val hits = ArrayList<GlobalHit>()
        for ((contactId, messages) in chats) {
            for (m in messages) {
                if (de.devteck.aeroxchat.util.Disappearing.isExpired(m.expiresAt, now)) continue
                val text = searchableText(m) ?: continue
                val (snip, range) = snippet(text, q) ?: continue
                hits.add(GlobalHit(contactId, m.id, m.timestamp, m.isFromMe, snip, range))
            }
        }
        return hits.sortedByDescending { it.timestamp }.take(limit)
    }
}
