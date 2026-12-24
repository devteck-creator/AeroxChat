package de.devteck.aeroxchat.model

import de.devteck.aeroxchat.network.SendError

/** Werte für [ChatMessage.sendStatus] und die Texte dazu in der Sprechblase. */
object SendStatus {
    const val SENT = "sent"
    const val PENDING = "pending"
    const val PENDING_QUEUE_FULL = "pending_queue_full"
    const val PENDING_SERVER_FULL = "pending_server_full"
    const val PENDING_NO_TOR = "pending_no_tor"
    const val FAILED = "failed"
    const val FAILED_TOO_LARGE = "failed_too_large"

    /** Status für eine Nachricht, die noch einmal versucht wird. */
    fun pendingFor(error: SendError): String = when (error) {
        SendError.QUEUE_FULL -> PENDING_QUEUE_FULL
        SendError.SERVER_FULL -> PENDING_SERVER_FULL
        SendError.NO_TOR -> PENDING_NO_TOR
        else -> PENDING
    }

    fun isFailed(status: String): Boolean = status == FAILED || status == FAILED_TOO_LARGE

    fun label(status: String): String = when (status) {
        FAILED_TOO_LARGE -> "zu groß, nicht zugestellt"
        FAILED -> "nicht zugestellt"
        PENDING_QUEUE_FULL -> "Postfach des Empfängers voll, wird erneut versucht"
        PENDING_SERVER_FULL -> "Server voll, wird erneut versucht"
        PENDING_NO_TOR -> "wartet auf Tor"
        else -> "wird gesendet …"
    }
}
