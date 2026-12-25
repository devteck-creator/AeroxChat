package de.devteck.aeroxchat.util

import de.devteck.aeroxchat.model.ChatMessage

/**
 * Reihenfolge im Chat. Jede Nachricht geht auf einem eigenen Weg zum Server, eine spätere kann also früher ankommen.
 * Der Absender schickt deshalb verschlüsselt mit, wann er geschrieben hat. Verglichen wird nur unter Nachrichten desselben
 * Absenders, eine falsch gehende Uhr verschiebt also nichts gegenüber den eigenen. Reine Funktionen, per Unit-Test geprüft.
 */
object MessageOrder {
    private const val CLOCK_JUMP_MS = 5_000L

    /** Schreibzeit einer eigenen Nachricht. Wurde die Uhr zurückgestellt, zählt sie trotzdem als später. */
    fun sentAt(messages: List<ChatMessage>, messageId: String): Long {
        var last = 0L
        for (m in messages) {
            if (!m.isFromMe) continue
            val at = if (last - m.timestamp > CLOCK_JUMP_MS) last + 1 else m.timestamp
            if (m.id == messageId) return at
            last = maxOf(last, at)
        }
        return 0L
    }

    /** Fügt [message] ein, vor allem, was derselbe Absender später geschrieben hat. */
    fun insert(messages: List<ChatMessage>, message: ChatMessage): List<ChatMessage> {
        val at = if (message.isFromMe || message.sentAt <= 0L) -1
                 else messages.indices.filter { !messages[it].isFromMe && messages[it].sentAt > message.sentAt }.minByOrNull { messages[it].timestamp } ?: -1
        if (at < 0) return messages + message
        // Angezeigt wird nach Zeit, bei gleicher Zeit in der gespeicherten Reihenfolge.
        val placed = message.copy(timestamp = minOf(message.timestamp, messages[at].timestamp))
        return messages.subList(0, at) + placed + messages.subList(at, messages.size)
    }
}
