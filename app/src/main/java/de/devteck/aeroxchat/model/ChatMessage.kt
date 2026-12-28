package de.devteck.aeroxchat.model

import java.util.UUID

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val senderId: String,
    val recipientId: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isFromMe: Boolean,
    val isEdited: Boolean = false,
    val isDeleted: Boolean = false,
    val replyToText: String? = null,
    val replyToMessageId: String? = null,
    val msgType: String = "text", // "text", "audio", "image", or "video"
    val durationMs: Long = 0L,
    /** "sent" (Standard), "delivered" (liegt beim Empfänger), "pending" (wird erneut versucht) oder "failed" (nicht zugestellt). */
    val sendStatus: String = "sent",
    /** Zeitpunkt, an dem die Nachricht gelöscht wird (0 = nie). */
    val expiresAt: Long = 0L,
    /** Dauer, die nach dem Lesen bis zur Löschung läuft (0 = keine selbstlöschende Nachricht). */
    val disappearMs: Long = 0L,
    /** Einmal ansehbares Bild oder Video: der Empfänger kann es genau einmal öffnen, danach ist die Datei gelöscht. */
    val viewOnce: Boolean = false,
    /** Ein Einmal-Medium wurde bereits geöffnet (oder beim Absender: nie gespeichert). */
    val viewed: Boolean = false,
    /** Empfangen: wann der Absender geschrieben hat (seine Uhr), nur für die Reihenfolge. 0 = unbekannt. */
    val sentAt: Long = 0L
)
