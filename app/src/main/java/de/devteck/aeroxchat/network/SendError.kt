package de.devteck.aeroxchat.network

/** Grund, warum der Server eine Nachricht nicht angenommen hat. */
enum class SendError {
    /** 413: Die Nachricht ist größer als erlaubt. Wiederholen ist sinnlos. */
    TOO_LARGE,

    /** 429 "queue_full": Das Postfach des Empfängers ist voll. Später erneut versuchen. */
    QUEUE_FULL,

    /** 503 "server_full": Der Server hat keinen Platz mehr. Später erneut versuchen. */
    SERVER_FULL,

    /** 403 "pass_rejected": Der Zustellausweis des Empfängers gilt nicht mehr. Erst einen neuen holen. */
    PASS_REJECTED,

    /** Tor erreicht den Server nicht, obwohl das Handy Netz hat. Es wurde nichts gesendet. */
    NO_TOR,

    /** Kein Netz, Zeitüberschreitung oder ein anderer Fehler. */
    OTHER;

    companion object {
        fun fromHttp(code: Int, body: String): SendError = when {
            code == 413 -> TOO_LARGE
            code == 403 && body.contains("pass_rejected") -> PASS_REJECTED
            code == 429 && body.contains("queue_full") -> QUEUE_FULL
            code == 503 && body.contains("server_full") -> SERVER_FULL
            else -> OTHER
        }
    }
}

class SendFailedException(val error: SendError, message: String) : Exception(message)
