package de.devteck.aeroxchat.ui.chat

import de.devteck.aeroxchat.model.ChatMessage
import de.devteck.aeroxchat.model.SendStatus
import de.devteck.aeroxchat.util.LocalStorageManager
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Datum und Uhrzeit im Chat und in der Chatliste. */
object ChatDates {
    private val german = Locale.GERMAN
    private val clock = DateTimeFormatter.ofPattern("HH:mm", german)
    private val short = DateTimeFormatter.ofPattern("dd.MM.yy", german)
    private val weekday = DateTimeFormatter.ofPattern("EEEE", german)
    private val dayMonth = DateTimeFormatter.ofPattern("d. MMMM", german)
    private val dayMonthYear = DateTimeFormatter.ofPattern("d. MMMM yyyy", german)

    fun day(timestamp: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()

    fun time(timestamp: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        if (timestamp <= 1000L) "" else clock.format(Instant.ofEpochMilli(timestamp).atZone(zone))

    private fun recent(day: LocalDate, today: LocalDate): String? = when (ChronoUnit.DAYS.between(day, today)) {
        0L -> "Heute"
        1L -> "Gestern"
        in 2L..6L -> weekday.format(day)
        else -> null
    }

    /** Trenner zwischen den Tagen im Chat. */
    fun separator(day: LocalDate, today: LocalDate): String =
        recent(day, today) ?: (if (day.year == today.year) dayMonth else dayMonthYear).format(day)

    /** Rechts in der Chatliste: heute die Uhrzeit, sonst der Tag. */
    fun inList(timestamp: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        if (timestamp <= 1000L) return ""
        val day = day(timestamp, zone)
        val today = day(now, zone)
        return if (day == today) time(timestamp, zone) else recent(day, today) ?: short.format(day)
    }
}

sealed class ChatUiItem {
    abstract val key: String

    /** [first] und [last]: Anfang und Ende einer Gruppe direkt aufeinanderfolgender Nachrichten derselben Person. */
    data class MessageItem(val message: ChatMessage, val day: String, val first: Boolean = true, val last: Boolean = true) : ChatUiItem() {
        override val key get() = message.id
    }

    data class DateHeaderItem(val dateStr: String, override val key: String) : ChatUiItem()
    data class UnreadItem(val count: Int) : ChatUiItem() {
        override val key get() = "unread_divider"
    }
}

/** Ordnet die Nachrichten eines Chats für die Anzeige. Reine Logik. */
object ChatLayout {
    private const val GROUP_GAP_MS = 5 * 60_000L

    /** Neueste zuerst, so wie die Liste gezeichnet wird. [firstUnread]: Darüber kommt der Trenner „Ungelesen“. */
    fun build(
        messages: List<ChatMessage>,
        firstUnread: String? = null,
        unread: Int = 0,
        now: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): List<ChatUiItem> {
        val sorted = messages.sortedWith(compareBy({ !isStart(it) }, { it.timestamp }))
        val today = ChatDates.day(now, zone)
        val out = ArrayList<ChatUiItem>(sorted.size + 16)
        val seen = HashSet<String>()
        var lastDay: LocalDate? = null
        var label = ""
        var before: ChatMessage? = null
        for (msg in sorted) {
            val notice = isSystemNotice(msg)
            if (!notice) {
                val day = ChatDates.day(msg.timestamp, zone)
                if (day != lastDay) {
                    label = ChatDates.separator(day, today)
                    val key = "date_$day"
                    if (seen.add(key)) out.add(ChatUiItem.DateHeaderItem(label, key))
                    lastDay = day
                    before = null
                }
            }
            if (msg.id == firstUnread && unread > 0) {
                out.add(ChatUiItem.UnreadItem(unread))
                before = null
            }
            val joined = !notice && before != null && before.isFromMe == msg.isFromMe && msg.timestamp - before.timestamp <= GROUP_GAP_MS
            if (joined) {
                val i = out.lastIndex
                out[i] = (out[i] as ChatUiItem.MessageItem).copy(last = false)
            }
            // Doppelte IDs würden die Liste abstürzen lassen. Der Zusatz bleibt bei jedem Neuzeichnen gleich.
            var id = msg.id
            var n = 1
            while (!seen.add(id)) id = "${msg.id}_${n++}"
            out.add(ChatUiItem.MessageItem(if (id == msg.id) msg else msg.copy(id = id), label, first = !joined))
            before = if (notice) null else msg
        }
        out.reverse()
        return out
    }

    /** Der grüne Hinweis zur Verschlüsselung. Er steht immer ganz oben. */
    fun isStart(msg: ChatMessage): Boolean = msg.text == "Chat gestartet"

    /**
     * Verteilt einen Chat, der das Fenster nicht füllt ([sizes] von oben nach unten): Nachrichten unten beim Eingabefeld,
     * mit [startOnTop] der oberste Eintrag am oberen Rand.
     */
    fun arrange(total: Int, sizes: IntArray, startOnTop: Boolean, out: IntArray) {
        var y = total - sizes.sum()
        for (i in sizes.indices) {
            out[i] = y
            y += sizes[i]
        }
        if (startOnTop && sizes.isNotEmpty()) out[0] = 0
    }

    /** Die erste von [count] ungelesenen Nachrichten. */
    fun firstUnread(messages: List<ChatMessage>, count: Int): String? =
        if (count <= 0) null
        else messages.filter { !it.isFromMe && !isSystemNotice(it) }.sortedBy { it.timestamp }.takeLast(count).firstOrNull()?.id

    /** Die Nachricht, auf die geantwortet wurde. Vom Kontakt kommt nur der zitierte Text, keine Kennung. */
    fun quoted(messages: List<ChatMessage>, reply: ChatMessage): ChatMessage? {
        reply.replyToMessageId?.let { id -> messages.firstOrNull { it.id == id }?.let { return it } }
        val text = reply.replyToText ?: return null
        return messages.filter { it.id != reply.id && it.timestamp <= reply.timestamp && !isSystemNotice(it) && !it.isDeleted && getMessageReplyPreview(it) == text }
            .maxByOrNull { it.timestamp }
    }

    /** Bis zu drei Emojis ohne weiteren Text werden groß gezeigt. */
    fun isBigEmoji(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || t.length > 24) return false
        var symbols = 0
        var i = 0
        var joined = false
        while (i < t.length) {
            val c = t.codePointAt(i)
            i += Character.charCount(c)
            when {
                c == 0x200D -> joined = true
                c == 0xFE0F || c in 0x1F3FB..0x1F3FF || c == 0x20 -> {}
                c in 0x1F000..0x1FAFF || c in 0x2600..0x27BF || c in 0x2B00..0x2BFF -> {
                    if (!joined) symbols++
                    joined = false
                }
                else -> return false
            }
        }
        // Flaggen bestehen aus zwei Zeichen.
        return symbols in 1..3 || (symbols <= 6 && t.codePoints().allMatch { it in 0x1F1E6..0x1F1FF || it == 0x20 })
    }
}

/** Was in der Chatliste unter dem Namen steht. */
data class ChatPreview(
    val kind: Kind,
    val text: String,
    val timestamp: Long,
    val fromMe: Boolean,
    val sendStatus: String = SendStatus.SENT,
    val durationMs: Long = 0L
) {
    enum class Kind { TEXT, IMAGE, VIDEO, AUDIO, FILE, DELETED, NOTICE }

    companion object {
        fun of(messages: List<ChatMessage>): ChatPreview? {
            val m = messages.sortedBy { it.timestamp }.lastOrNull() ?: return null
            val once = m.viewOnce
            val (kind, text) = when {
                m.isDeleted || m.text.contains("Diese Nachricht wurde gelöscht") -> Kind.DELETED to "Diese Nachricht wurde gelöscht"
                m.text == "Chat gestartet" || m.text.startsWith("[TRIVOR_") -> Kind.NOTICE to "Verschlüsselter Chat gestartet"
                isSystemNotice(m) -> Kind.NOTICE to m.text.removePrefix("⚠️").trim()
                else -> when (LocalStorageManager.detectMessageType(m.msgType, m.text)) {
                    "image" -> Kind.IMAGE to if (once) "Einmal-Foto" else "Foto"
                    "video" -> Kind.VIDEO to if (once) "Einmal-Video" else "Video"
                    "audio" -> Kind.AUDIO to "Sprachnachricht"
                    "file" -> Kind.FILE to "Datei"
                    else -> Kind.TEXT to m.text.take(200).replace('\n', ' ')
                }
            }
            return ChatPreview(kind, text, m.timestamp, m.isFromMe && kind != Kind.NOTICE, m.sendStatus, if (kind == Kind.AUDIO) m.durationMs else 0L)
        }
    }
}
